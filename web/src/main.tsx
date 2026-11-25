import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import { keepPasswordManagersOut } from "./noAutofill";
import { ScreenGate } from "./ScreenGate";
import "./styles.css";

keepPasswordManagersOut();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <ScreenGate product="Data Quality">
      <App />
    </ScreenGate>
  </StrictMode>,
);
