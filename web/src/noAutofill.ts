// Password managers (Proton Pass, 1Password, Bitwarden, LastPass, Dashlane) take a field labelled "User name" or a
// password field in a settings form (connections, users) for a sign-in form, and pop up their own suggestions over it. Data Quality's
// fields are settings, not the person's own sign-in: each is marked so these managers leave it alone. The person's
// own sign-in (the sign-in page, Change password) is a form marked data-own-sign-in, and keeps the password manager.

const IGNORE: Record<string, string> = {
  "data-protonpass-ignore": "true",
  "data-1p-ignore": "true",
  "data-bwignore": "true",
  "data-lpignore": "true",
  "data-form-type": "other",
};

/** Marks one field (an input or a text area) unless it is the person's own sign-in. */
export function markField(el: Element) {
  if (!(el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement)) return;
  if (el instanceof HTMLInputElement && ["checkbox", "radio", "button", "submit", "file", "range", "color", "hidden"].includes(el.type)) return;
  if (el.closest("[data-own-sign-in]")) return;
  // a password setting keeps autocomplete="new-password" (browsers then fill nothing in); others are off
  if (!el.getAttribute("autocomplete")) el.setAttribute("autocomplete", "off");
  for (const [k, v] of Object.entries(IGNORE)) if (el.getAttribute(k) !== v) el.setAttribute(k, v);
}

/** Marks the fields there are now and every field added later. */
export function keepPasswordManagersOut(root: HTMLElement = document.body): MutationObserver {
  const mark = (n: Node) => {
    if (!(n instanceof Element)) return;
    markField(n);
    n.querySelectorAll("input, textarea").forEach(markField);
  };
  mark(root);
  const observer = new MutationObserver((changes) => {
    for (const c of changes) {
      if (c.type === "attributes") markField(c.target as Element);
      else c.addedNodes.forEach(mark);
    }
  });
  // an input can turn into a password field (type) or lose its marks when React re-renders it
  observer.observe(root, { childList: true, subtree: true, attributes: true, attributeFilter: ["type", "autocomplete"] });
  return observer;
}
