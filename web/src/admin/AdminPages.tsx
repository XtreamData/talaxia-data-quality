import type { Me } from "../api";
import type { AdminTab } from "../route";
import { AuditPage } from "./AuditPage";
import { ProjectsPage } from "./ProjectsPage";
import { SettingsPage } from "./SettingsPage";
import { UsersPage } from "./UsersPage";

/** Administration (administrators): users, projects and roles, settings, the audit log. */
export function AdminPages({ tab, me, onProjectsChanged }: { tab: AdminTab; me: Me; onProjectsChanged: () => void; onMeChanged: (m: Me) => void }) {
  if (!me.admin) {
    return (
      <div className="page">
        <div className="error">Administration is for administrators.</div>
      </div>
    );
  }
  switch (tab) {
    case "users":
      return <UsersPage me={me} />;
    case "projects":
      return <ProjectsPage onChanged={onProjectsChanged} />;
    case "settings":
      return <SettingsPage />;
    case "audit":
      return <AuditPage />;
  }
}
