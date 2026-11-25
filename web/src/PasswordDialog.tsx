import { useState } from "react";
import { api } from "./api";
import { Dialog } from "./Dialog";

export function PasswordDialog({ onClose }: { onClose: () => void }) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [again, setAgain] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  const save = async () => {
    setError(null);
    if (next !== again) return setError("The two new passwords differ.");
    try {
      await api.changePassword(current, next);
      setDone(true);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <Dialog
      title="Change password"
      width={480}
      onClose={onClose}
      foot={
        done ? (
          <>
            <span className="grow" />
            <button className="btn primary" onClick={onClose}>
              Close
            </button>
          </>
        ) : (
          <>
            <span className="grow" />
            <button className="btn" onClick={onClose}>
              Cancel
            </button>
            <button className="btn primary" onClick={save} disabled={!current || next.length < 10 || !again}>
              Change password
            </button>
          </>
        )
      }
    >
      {done ? (
        <div className="okbox">Your password is changed.</div>
      ) : (
        <form className="form" data-own-sign-in onSubmit={(e) => e.preventDefault()}>
          <label htmlFor="pc">Current password</label>
          <input id="pc" type="password" autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} />
          <label htmlFor="pn">New password</label>
          <input id="pn" type="password" autoComplete="new-password" value={next} onChange={(e) => setNext(e.target.value)} />
          <label htmlFor="pa">New password again</label>
          <input id="pa" type="password" autoComplete="new-password" value={again} onChange={(e) => setAgain(e.target.value)} />
          <span />
          <span className="note">At least 10 characters.</span>
          {error && (
            <>
              <span />
              <div className="error">{error}</div>
            </>
          )}
        </form>
      )}
    </Dialog>
  );
}
