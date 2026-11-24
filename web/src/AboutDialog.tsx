import { useEffect, useState } from "react";
import { api, webVersion, type PartVersion } from "./api";
import { Dialog } from "./Dialog";

/** Which version runs: the web app and the server, each with its Git commit, and the server's Java. */
export function AboutDialog({ onClose }: { onClose: () => void }) {
  const [web, setWeb] = useState<PartVersion | null>(null);
  const [server, setServer] = useState<PartVersion | null>(null);
  useEffect(() => {
    webVersion().then(setWeb);
    api.version().then(setServer).catch(() => setServer({ version: "not reachable" }));
  }, []);
  const row = (label: string, v: PartVersion | null) => (
    <tr>
      <td>{label}</td>
      <td>{v?.version ?? "…"}</td>
      <td className="mono">{v?.commit ? v.commit.slice(0, 10) : ""}</td>
      <td>{v?.java ?? ""}</td>
    </tr>
  );
  return (
    <Dialog
      title={`Talaxia Data Quality ${server?.version && server.version !== "dev" ? server.version : ""}`}
      width={560}
      onClose={onClose}
      foot={
        <>
          <span className="grow" />
          <button className="btn primary" onClick={onClose}>
            Close
          </button>
        </>
      }
    >
      <p className="muted" style={{ margin: 0 }}>
        Profiling the tables of databases. A prototype: its own users, projects and storage.
      </p>
      <table className="list">
        <thead>
          <tr>
            <th>Part</th>
            <th>Version</th>
            <th>Commit</th>
            <th>Java</th>
          </tr>
        </thead>
        <tbody>
          {row("Web app", web)}
          {row("Server", server)}
        </tbody>
      </table>
    </Dialog>
  );
}
