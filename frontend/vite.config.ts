import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

// The dev server proxies /api to the Spring Boot backend, so the browser never needs CORS
// and provider API keys never reach the browser.
export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5173,
    proxy: {
      "/api": { target: process.env.PROMPTLAB_API_URL ?? "http://localhost:8080", changeOrigin: true },
      "/v3/api-docs": { target: process.env.PROMPTLAB_API_URL ?? "http://localhost:8080", changeOrigin: true },
      "/swagger-ui": { target: process.env.PROMPTLAB_API_URL ?? "http://localhost:8080", changeOrigin: true },
    },
  },
});
