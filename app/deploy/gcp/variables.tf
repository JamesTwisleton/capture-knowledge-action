variable "project_id" {
  description = "The Google Cloud project's ID, for example cka-481516."
  type        = string
}

variable "hostname" {
  description = "The name people will open, for example cka.example.com. No https://."
  type        = string
  validation {
    condition     = can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.hostname))
    error_message = "Only the name, in small letters, for example cka.example.com."
  }
}

variable "alert_email" {
  description = "Who is emailed when CKA does not answer or was not backed up."
  type        = string
}

variable "region" {
  description = "Where the machine, notes and backups are. The default is London."
  type        = string
  default     = "europe-west2"
}

variable "zone" {
  description = "Which of the region's data centres: a letter."
  type        = string
  default     = "b"
}

variable "machine_type" {
  description = "The default has 4 GB of memory."
  type        = string
  default     = "e2-medium"
}

variable "disk_size_gb" {
  description = "For notes, database, images and two weeks of backups. It can grow later, never shrink. Restart the machine after growing it."
  type        = number
  default     = 30
}

variable "repository" {
  description = "Where the machine gets CKA's code. Change it if you run your own copy."
  type        = string
  default     = "https://github.com/JamesTwisleton/capture-knowledge-action.git"
}
