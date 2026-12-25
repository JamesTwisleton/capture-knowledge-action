output "address" {
  description = "Point the hostname's A record here."
  value       = google_compute_address.cka.address
}

output "sign_in_redirect" {
  description = "Give this to the identity provider."
  value       = "https://${var.hostname}/login/oauth2/code/company"
}
