/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  // `next build` also writes a server holding only the packages it uses, for Dockerfile.production.
  output: 'standalone',
};

export default nextConfig;
