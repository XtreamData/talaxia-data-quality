import { render, screen } from "@testing-library/react";
import { describe, expect, test } from "vitest";
import { isPhone, misfit, ScreenGate, type Probe } from "./ScreenGate";

const laptop: Probe = { screenW: 1366, screenH: 768, windowW: 1366, windowH: 657, finePointer: true, phone: false };

describe("the screen-size check", () => {
  test("lets in laptops and desktops; keeps out phones, small screens, touch-only devices and small windows", () => {
    expect(misfit(laptop)).toBeNull();
    expect(misfit({ ...laptop, screenW: 2560, screenH: 1440, windowW: 2560, windowH: 1300 })).toBeNull();
    // a monitor turned upright
    expect(misfit({ ...laptop, screenW: 1080, screenH: 1920, windowW: 1080, windowH: 1800 })).toBe("window");
    // a sharp phone counts in CSS pixels; "Desktop site" makes it no wider
    expect(misfit({ ...laptop, screenW: 412, screenH: 915, windowW: 980, windowH: 1800, phone: false })).toBe("screen");
    expect(misfit({ ...laptop, phone: true })).toBe("phone");
    // a large tablet, by touch
    expect(misfit({ ...laptop, screenW: 1366, screenH: 1024, finePointer: false })).toBe("touch");
    // a 1920 × 1080 laptop at 150 % scaling
    expect(misfit({ ...laptop, screenW: 1280, screenH: 720, windowW: 1280, windowH: 600 })).toBe("screen");
    expect(misfit({ ...laptop, windowW: 1200 })).toBe("window");
    expect(misfit({ ...laptop, windowH: 560 })).toBe("window");
  });

  test("knows phones by their user-agent string or Chrome's mobile hint", () => {
    expect(isPhone("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")).toBe(true);
    expect(isPhone("Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1")).toBe(true);
    expect(isPhone("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36")).toBe(false);
    expect(isPhone("Mozilla/5.0 (X11; Linux x86_64)", true)).toBe(true);
  });

  test("shows the message instead of the app where it does not fit (jsdom: a 0 × 0 screen)", () => {
    render(
      <ScreenGate product="Data Quality">
        <p>the app</p>
      </ScreenGate>,
    );
    expect(screen.queryByText("the app")).toBeNull();
    expect(screen.getByRole("heading", { name: "This screen is too small" })).toBeInTheDocument();
    expect(screen.getByText(/at least 1366 × 768/)).toBeInTheDocument();
  });
});
