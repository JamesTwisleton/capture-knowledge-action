# CKA on one Google Cloud machine. docs/google-cloud.md says how to use this, from a browser.
#
# No key and no setting of CKA's is in here or in Terraform's state: a person types them into Secret
# Manager, and the machine reads them when it starts.

terraform {
  required_version = ">= 1.5.7" # what Infrastructure Manager runs
  required_providers {
    google = {
      source  = "hashicorp/google"
      version = "~> 8.12"
    }
  }
}

provider "google" {
  project = var.project_id
  region  = local.region
}

locals {
  region = "europe-west2" # London. The commands in docs/google-cloud.md name it too.
  # Each is one of CKA's settings and the name of the file it is read from. Secret Manager allows no
  # dots in a name, so there they are hyphens.
  keys = toset([
    "cka.capture.google-drive.client-id",
    "cka.capture.google-drive.client-secret",
    "cka.capture.google-drive.refresh-token",
    "cka.jev.api-key",
    "cka.llm.api-key",
    "cka.workitem.github.token",
    "spring.security.oauth2.client.registration.company.client-secret",
  ])
  secrets = toset(concat(["cka-settings"], [for key in local.keys : replace(key, ".", "-")]))
}

resource "google_project_service" "needed" {
  for_each = toset(["cloudresourcemanager", "compute", "iam", "iap", "monitoring", "secretmanager", "storage"])
  service  = "${each.key}.googleapis.com"
  # Other things in the project may use them too.
  disable_on_destroy = false
}

# --- Who can reach it --------------------------------------------------------------------

# A network of its own, because a project's default one lets the whole internet try to sign in over SSH.
resource "google_compute_network" "cka" {
  name                    = "cka"
  auto_create_subnetworks = false
  depends_on              = [google_project_service.needed]
}

resource "google_compute_subnetwork" "cka" {
  name          = "cka"
  network       = google_compute_network.cka.id
  ip_cidr_range = "10.10.0.0/28"
}

# 80 answers Let's Encrypt and sends everybody else to 443.
resource "google_compute_firewall" "web" {
  name          = "cka-web"
  network       = google_compute_network.cka.id
  source_ranges = ["0.0.0.0/0"]
  allow {
    protocol = "tcp"
    ports    = ["80", "443"]
  }
}

# Google's own tunnel, which asks for a Google account with a role in this project first.
resource "google_compute_firewall" "ssh" {
  name          = "cka-ssh-through-google"
  network       = google_compute_network.cka.id
  source_ranges = ["35.235.240.0/20"]
  allow {
    protocol = "tcp"
    ports    = ["22"]
  }
}

resource "google_compute_address" "cka" {
  name       = "cka"
  depends_on = [google_project_service.needed]
}

# --- The machine -------------------------------------------------------------------------

# Google encrypts every disk. Everything worth keeping is on this one, so that the machine can be replaced.
resource "google_compute_disk" "data" {
  name       = "cka-data"
  type       = "pd-balanced"
  zone       = "${local.region}-b"
  size       = var.disk_size_gb
  depends_on = [google_project_service.needed]
  lifecycle {
    prevent_destroy = true
  }
}

resource "google_compute_instance" "cka" {
  name                      = "cka"
  machine_type              = var.machine_type
  zone                      = "${local.region}-b"
  allow_stopping_for_update = true

  boot_disk {
    initialize_params {
      image = "debian-cloud/debian-13"
      size  = 10
    }
  }
  attached_disk {
    source      = google_compute_disk.data.id
    device_name = "cka-data" # boot.sh finds it by this name
  }
  network_interface {
    subnetwork = google_compute_subnetwork.cka.id
    access_config {
      nat_ip = google_compute_address.cka.address
    }
  }
  shielded_instance_config {
    enable_secure_boot = true
  }
  service_account {
    email = google_service_account.machine.email
    # What it may do is decided by its roles, below. Secret Manager accepts no narrower scope.
    scopes = ["cloud-platform"]
  }
  metadata = {
    enable-oslogin         = "TRUE"
    block-project-ssh-keys = "TRUE"
    startup-script         = "#!/bin/bash\n${file("${path.module}/google.sh")}\n${file("${path.module}/boot.sh")}"
    cka-repository         = var.repository
    cka-hostname           = var.hostname
    cka-bucket             = google_storage_bucket.backups.name
    cka-keys               = join(" ", local.keys)
  }
}

resource "google_service_account" "machine" {
  account_id   = "cka-machine"
  display_name = "The machine CKA runs on"
  depends_on   = [google_project_service.needed]
}

# --- Keys and settings -------------------------------------------------------------------

resource "google_secret_manager_secret" "cka" {
  for_each  = local.secrets
  secret_id = each.key
  replication {
    auto {}
  }
  depends_on = [google_project_service.needed]
}

resource "google_secret_manager_secret_iam_member" "machine_reads" {
  for_each  = google_secret_manager_secret.cka
  secret_id = each.value.id
  role      = "roles/secretmanager.secretAccessor"
  member    = google_service_account.machine.member
}

# --- Backups -----------------------------------------------------------------------------

# Not on the machine's disk, so a lost disk loses at most a day.
resource "google_storage_bucket" "backups" {
  name                        = "${var.project_id}-cka-backups"
  location                    = local.region
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"
  # 14 days, and then really gone: Google otherwise keeps what is deleted for another week.
  lifecycle_rule {
    condition {
      age = 14
    }
    action {
      type = "Delete"
    }
  }
  soft_delete_policy {
    retention_duration_seconds = 0
  }
  depends_on = [google_project_service.needed]
}

# It can add backups and read them, not delete or replace one. So whoever breaks in cannot destroy them.
resource "google_storage_bucket_iam_member" "machine" {
  for_each = toset(["roles/storage.objectCreator", "roles/storage.objectViewer"])
  bucket   = google_storage_bucket.backups.name
  role     = each.key
  member   = google_service_account.machine.member
}

# --- Being told when something is wrong --------------------------------------------------

resource "google_project_iam_member" "machine_reports" {
  project = var.project_id
  role    = "roles/monitoring.metricWriter"
  member  = google_service_account.machine.member
}

resource "google_monitoring_notification_channel" "email" {
  display_name = "CKA"
  type         = "email"
  labels       = { email_address = var.alert_email }
  depends_on   = [google_project_service.needed]
}

# nightly.sh reports it every hour.
resource "google_monitoring_metric_descriptor" "backup_age" {
  type         = "custom.googleapis.com/cka/hours_since_backup"
  metric_kind  = "GAUGE"
  value_type   = "DOUBLE"
  display_name = "Hours since CKA's last backup"
  description  = "Since one was copied to the bucket."
  depends_on   = [google_project_service.needed]
}

# The second condition is for a machine that is stopped or cannot report.
resource "google_monitoring_alert_policy" "backup" {
  display_name          = "CKA has not been backed up"
  combiner              = "OR"
  notification_channels = [google_monitoring_notification_channel.email.id]
  conditions {
    display_name = "The last backup is more than 26 hours old"
    condition_threshold {
      filter          = "resource.type = \"global\" AND metric.type = \"${google_monitoring_metric_descriptor.backup_age.type}\""
      comparison      = "COMPARISON_GT"
      threshold_value = 26
      duration        = "0s"
      aggregations {
        alignment_period   = "3600s"
        per_series_aligner = "ALIGN_MAX"
      }
    }
  }
  conditions {
    display_name = "The machine has not reported for 4 hours"
    condition_absent {
      filter   = "resource.type = \"global\" AND metric.type = \"${google_monitoring_metric_descriptor.backup_age.type}\""
      duration = "14400s"
      aggregations {
        alignment_period   = "3600s"
        per_series_aligner = "ALIGN_MAX"
      }
    }
  }
  documentation {
    content = "Last night's backup did not reach the bucket. See \"When an email arrives\" in docs/google-cloud.md."
  }
}

# From outside, so it also notices a wrong DNS record or an expired certificate.
resource "google_monitoring_uptime_check_config" "site" {
  display_name = "CKA answers"
  timeout      = "10s"
  period       = "300s"
  http_check {
    path         = "/actuator/health"
    port         = 443
    use_ssl      = true
    validate_ssl = true
  }
  content_matchers {
    content = "\"UP\""
  }
  monitored_resource {
    type   = "uptime_url"
    labels = { project_id = var.project_id, host = var.hostname }
  }
  depends_on = [google_project_service.needed]
}

resource "google_monitoring_alert_policy" "site" {
  display_name          = "CKA does not answer"
  combiner              = "OR"
  notification_channels = [google_monitoring_notification_channel.email.id]
  conditions {
    display_name = "More than one place cannot reach it, for 10 minutes"
    condition_threshold {
      filter          = "resource.type = \"uptime_url\" AND metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND metric.labels.check_id = \"${google_monitoring_uptime_check_config.site.uptime_check_id}\""
      comparison      = "COMPARISON_GT"
      threshold_value = 1
      duration        = "600s"
      aggregations {
        alignment_period     = "1200s"
        per_series_aligner   = "ALIGN_NEXT_OLDER"
        cross_series_reducer = "REDUCE_COUNT_FALSE"
        group_by_fields      = ["resource.label.*"]
      }
    }
  }
  documentation {
    content = "https://${var.hostname} does not answer. See \"When an email arrives\" in docs/google-cloud.md."
  }
}
