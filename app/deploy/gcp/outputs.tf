output "address" {
  description = "Point the hostname's A record here."
  value       = google_compute_address.cka.address
}
