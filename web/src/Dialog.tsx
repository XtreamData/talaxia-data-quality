import { useEffect, type ReactNode } from "react";

/** A dialog over the page: a title, a body, a foot of buttons. Escape closes it. */
export function Dialog({
  title,
  sub,
  width = 560,
  onClose,
  children,
  foot,
}: {
  title: string;
  sub?: ReactNode;
  width?: number;
  onClose: () => void;
  children: ReactNode;
  foot: ReactNode;
}) {
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", key);
    return () => window.removeEventListener("keydown", key);
  }, [onClose]);
  return (
    <div className="overlay">
      <div className="dialog" role="dialog" aria-modal="true" aria-label={title} style={{ width }}>
        <div className="dialog-head">
          <h2>{title}</h2>
          {sub && <span className="muted small">{sub}</span>}
          <button className="x" aria-label="Close" onClick={onClose}>
            ×
          </button>
        </div>
        <div className="dialog-body">{children}</div>
        <div className="dialog-foot">{foot}</div>
      </div>
    </div>
  );
}

/** Are you sure? One sentence, and the button that does it. */
export function Confirm({ title, text, action, danger, onConfirm, onClose }: {
  title: string;
  text: ReactNode;
  action: string;
  danger?: boolean;
  onConfirm: () => Promise<void> | void;
  onClose: () => void;
}) {
  return (
    <Dialog
      title={title}
      width={460}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className={`btn ${danger ? "danger" : "primary"}`} onClick={async () => {
            await onConfirm();
            onClose();
          }}>
            {action}
          </button>
        </>
      }
    >
      <p style={{ margin: 0 }}>{text}</p>
    </Dialog>
  );
}
