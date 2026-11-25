import { useCallback, useEffect, useState } from "react";
import { ApiError, api, type Me } from "./api";
import { LoginPage } from "./LoginPage";
import { Shell } from "./Shell";

/** Signed in: the app; otherwise the sign-in page. A request answered 401 later (session ended) goes back to sign-in. */
export function App() {
  const [me, setMe] = useState<Me | null | undefined>(undefined);
  const [failure, setFailure] = useState<string | null>(null);

  const load = useCallback(() => {
    api
      .me()
      .then((m) => {
        setMe(m);
        setFailure(null);
      })
      .catch((e) => {
        if (e instanceof ApiError && e.status === 401) setMe(null);
        else setFailure(e instanceof Error ? e.message : String(e));
      });
  }, []);

  useEffect(load, [load]);
  useEffect(() => {
    const out = () => setMe(null);
    window.addEventListener("dq-signed-out", out);
    return () => window.removeEventListener("dq-signed-out", out);
  }, []);

  if (failure) {
    return (
      <div className="login">
        <div className="login-card">
          <h2>Data Quality is not reachable</h2>
          <p className="muted">{failure}</p>
          <button className="btn" onClick={load}>
            Try again
          </button>
        </div>
      </div>
    );
  }
  if (me === undefined) return null;
  if (me === null) return <LoginPage onSignedIn={setMe} />;
  return <Shell me={me} onMeChanged={setMe} onSignedOut={() => setMe(null)} />;
}
