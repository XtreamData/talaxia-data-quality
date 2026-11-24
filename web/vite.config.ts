import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// In development Data Quality's server runs on :8082; the app reaches it through Vite, so cookies stay same-origin.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5175,
    proxy: {
      "/api": { target: process.env.TALAXIA_DQ_API ?? "http://localhost:8082", changeOrigin: false },
    },
  },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./src/test-setup.ts"],
  },
});
