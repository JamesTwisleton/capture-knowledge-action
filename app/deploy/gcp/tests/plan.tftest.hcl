# What Terraform would create, checked without a Google account. verify-gcp.sh runs it.
mock_provider "google" {
  mock_resource "google_service_account" {
    defaults = { member = "serviceAccount:made-up@example.com", email = "made-up@example.com" }
  }
}

variables {
  project_id  = "made-up"
  hostname    = "cka.example.com"
  alert_email = "someone@example.com"
}

run "what_it_makes" {
  command = apply # of the stand-in, so it makes nothing

  assert {
    condition = (toset(one(google_compute_firewall.web.allow).ports) == toset(["80", "443"])
      && google_compute_firewall.ssh.source_ranges == toset(["35.235.240.0/20"])
    && toset(one(google_compute_firewall.ssh.allow).ports) == toset(["22"]))
    error_message = "The internet may reach 80 and 443 only, and SSH only through Google's tunnel."
  }
  assert {
    condition = (one(google_storage_bucket.backups.lifecycle_rule[0].condition).age == 14
      && one(google_storage_bucket.backups.lifecycle_rule[0].action).type == "Delete"
    && google_storage_bucket.backups.soft_delete_policy[0].retention_duration_seconds == 0)
    error_message = "A backup must be gone after 14 days."
  }
  assert {
    condition     = google_storage_bucket.backups.public_access_prevention == "enforced"
    error_message = "The bucket can be made public."
  }
  assert {
    condition     = toset(keys(google_storage_bucket_iam_member.machine)) == toset(["roles/storage.objectCreator", "roles/storage.objectViewer"])
    error_message = "The machine can delete backups."
  }
  assert {
    condition = (google_monitoring_alert_policy.backup.conditions[0].condition_threshold[0].threshold_value == 26
      && google_monitoring_alert_policy.backup.conditions[0].condition_threshold[0].comparison == "COMPARISON_GT"
      && google_monitoring_alert_policy.backup.conditions[1].condition_absent[0].duration == "14400s"
    && alltrue([for c in google_monitoring_alert_policy.backup.conditions : strcontains(jsonencode(c), "custom.googleapis.com/cka/hours_since_backup")]))
    error_message = "No email for a backup older than 26 hours, or for a machine that says nothing."
  }
  assert {
    condition     = google_monitoring_notification_channel.email.labels.email_address == "someone@example.com"
    error_message = "The alerts go to nobody."
  }
  assert {
    condition     = length(google_secret_manager_secret.cka) == 8
    error_message = "A key has no place in Secret Manager."
  }
}

run "a_web_address_is_not_a_name" {
  command = plan
  variables {
    hostname = "https://cka.example.com"
  }
  expect_failures = [var.hostname]
}
