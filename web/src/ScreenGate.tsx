import { useEffect, useRef, useState, type ReactNode } from "react";

// Talaxia is made for laptops and desktop computers only (an intentional decision): on a phone, a tablet used by touch
// or a small screen, a message replaces the app before anything loads; on a computer whose window is made too small,
// the message covers the app until the window is larger again (nothing is lost). Sizes are CSS pixels (what fits on
// the screen, not how sharp it is: a 1440 × 3200 phone is about 412 × 915). This file is the same in the studio, the
// Ops Center and Data Quality.

/** The smallest screen, and window, the apps are used on. */
export const MIN_SCREEN = { w: 1366, h: 768 };
/** A window on a 1366 × 768 screen: browser bars and the taskbar take the rest of the height. */
export const MIN_WINDOW = { w: 1366, h: 600 };

export interface Probe {
  screenW: number;
  screenH: number;
  windowW: number;
  windowH: number;
  /** A mouse or trackpad (any-pointer: fine). */
  finePointer: boolean;
  /** The browser says it is a phone (its user-agent string, or Chrome's mobile hint). */
  phone: boolean;
}

export type Misfit = "phone" | "screen" | "touch" | "window" | null;

/** What keeps this device, or window, from the app: null when it fits. */
export function misfit(p: Probe): Misfit {
  if (p.phone) return "phone";
  // a monitor turned upright counts with its long side
  if (Math.max(p.screenW, p.screenH) < MIN_SCREEN.w || Math.min(p.screenW, p.screenH) < MIN_SCREEN.h) return "screen";
  if (!p.finePointer) return "touch";
  if (p.windowW < MIN_WINDOW.w || p.windowH < MIN_WINDOW.h) return "window";
  return null;
}

/** "Mobi" anywhere is how phone browsers say it (Mozilla's advice); iPhones and old Windows phones say their name. */
export function isPhone(userAgent: string, mobileHint?: boolean): boolean {
  return mobileHint === true || /Mobi|iPhone|iPod|Windows Phone/i.test(userAgent);
}

function probe(): Probe {
  const nav = navigator as Navigator & { userAgentData?: { mobile?: boolean } };
  return {
    screenW: window.screen.width,
    screenH: window.screen.height,
    windowW: window.innerWidth,
    windowH: window.innerHeight,
    finePointer: window.matchMedia?.("(any-pointer: fine)").matches ?? true,
    phone: isPhone(nav.userAgent, nav.userAgentData?.mobile),
  };
}

/**
 * Shows the app only where it fits. Before the app has started, a device that does not fit gets the message alone (no
 * sign-in page, nothing loaded); once started, anything that stops fitting (a window made smaller) gets the message
 * over the app, which stays as it was.
 */
export function ScreenGate({ product, children }: { product: string; children: ReactNode }) {
  const [p, setP] = useState(probe);
  const started = useRef(false);
  useEffect(() => {
    const update = () => setP(probe());
    window.addEventListener("resize", update);
    window.addEventListener("orientationchange", update);
    const mq = window.matchMedia?.("(any-pointer: fine)");
    mq?.addEventListener?.("change", update);
    return () => {
      window.removeEventListener("resize", update);
      window.removeEventListener("orientationchange", update);
      mq?.removeEventListener?.("change", update);
    };
  }, []);
  const why = misfit(p);
  if (!started.current && why !== null && why !== "window") return <SmallScreen product={product} why={why} p={p} />;
  started.current = true;
  return (
    <>
      {children}
      {why && <SmallScreen product={product} why={why} p={p} over />}
    </>
  );
}

const LOGO = (
  <svg width="28" height="28" viewBox="0 0 32 32" aria-hidden="true">
    <rect width="32" height="32" rx="7" fill="#1d659f" />
    <circle cx="9" cy="16" r="3.2" fill="#fff" />
    <circle cx="23" cy="9" r="3.2" fill="#fff" />
    <circle cx="23" cy="23" r="3.2" fill="#fff" />
    <path d="M12 15l8-5M12 17l8 5" stroke="#fff" strokeWidth="2" strokeLinecap="round" />
  </svg>
);

function SmallScreen({ product, why, p, over }: { product: string; why: Exclude<Misfit, null>; p: Probe; over?: boolean }) {
  const [instance, setInstance] = useState("");
  useEffect(() => {
    // the installation's name (PROD, ...), as the sign-in page has it; nothing when the server does not say
    // (Data Quality's own: /api/instance, {name})
    fetch("/api/instance", { credentials: "same-origin" })
      .then((r) => (r.ok ? r.json() : null))
      .then((d: { name?: string } | null) => setInstance(d?.name ?? ""))
      .catch(() => undefined);
  }, []);
  const windowOnly = why === "window";
  const title = windowOnly ? (p.windowW < MIN_WINDOW.w ? "The window is too narrow" : "The window is too small") : why === "touch" ? "This device has no mouse or trackpad" : "This screen is too small";
  const text = windowOnly
    ? `Make the browser window larger, at least ${MIN_WINDOW.w} pixels wide and ${MIN_WINDOW.h} high, to go on. Nothing you were doing is lost.`
    : why === "touch"
      ? `Talaxia ${product} is made for laptops and desktop computers, used with a mouse or a trackpad.`
      : `Talaxia ${product} is made for laptops and desktop computers. It needs a screen of at least ${MIN_SCREEN.w} × ${MIN_SCREEN.h}.`;

  return (
    <div className={`screen-gate${over ? " over" : ""}`} role="alert" aria-live="polite">
      <style>{CSS}</style>
      <div className="sg-box">
        <div className="sg-brand">
          {LOGO}
          <b>Talaxia</b>
          <span className="sg-product">{product}</span>
        </div>
        {instance && <span className="sg-inst">{instance}</span>}
        <h1>{title}</h1>
        <p>{text}</p>
        <span className="sg-size">
          {windowOnly ? `This window: ${p.windowW} × ${p.windowH}` : `This screen: ${p.screenW} × ${p.screenH}`}
        </span>
      </div>
    </div>
  );
}

const CSS = `
.screen-gate{position:fixed;inset:0;z-index:2147483000;display:flex;overflow:auto;padding:24px 16px;
  background:var(--bg,#eef1f4);color:var(--ink,#16202a);font-family:"Segoe UI",system-ui,-apple-system,"Helvetica Neue",Arial,sans-serif;font-size:15px;line-height:1.5}
.screen-gate.over{background:color-mix(in srgb,var(--bg,#eef1f4) 97%,transparent);backdrop-filter:blur(6px)}
.sg-box{margin:auto;max-width:360px;display:grid;gap:12px;justify-items:center;text-align:center}
.sg-brand{display:flex;align-items:center;gap:8px;font-size:18px}.sg-product{font-weight:600;color:var(--muted,#5b6875)}
.sg-inst{font-size:11px;letter-spacing:.05em;color:var(--muted,#5b6875);border:1px solid var(--line,#d6dde4);border-radius:10px;padding:0 9px}
.screen-gate h1{margin:8px 0 0;font-size:21px;line-height:1.25}
.screen-gate p{margin:0;color:var(--muted,#5b6875)}
.sg-size{font-size:12px;color:var(--faint,#8a96a2);font-variant-numeric:tabular-nums}
@media (prefers-color-scheme:dark){.screen-gate{background:var(--bg,#0e1318);color:var(--ink,#e2e8ee)}}
`;
