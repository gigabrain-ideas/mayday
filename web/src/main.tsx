import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter } from "react-router";
import "./index.css";
import { App } from "@/App";
import { startTelemetry } from "@/lib/telemetry";
import { ToastProvider } from "@/lib/toast";
import { TooltipProvider } from "@/components/ui";

startTelemetry();

try {
  const t = localStorage.getItem("mayday.theme");
  if (t === "dark" || (!t && window.matchMedia("(prefers-color-scheme: dark)").matches)) document.documentElement.classList.add("dark");
} catch { /* storage blocked */ }

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <BrowserRouter>
      <ToastProvider>
        <TooltipProvider>
          <App />
        </TooltipProvider>
      </ToastProvider>
    </BrowserRouter>
  </StrictMode>,
);
