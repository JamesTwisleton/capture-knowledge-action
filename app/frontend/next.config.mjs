/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  // Another website could lay CKA's buttons, unseen, under a click meant for its own.
  headers: async () => [{ source: '/:path*', headers: [{ key: 'Content-Security-Policy', value: "frame-ancestors 'none'" }] }],
};

export default nextConfig;
