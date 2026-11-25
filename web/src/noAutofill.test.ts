import { afterEach, expect, it } from "vitest";
import { keepPasswordManagersOut } from "./noAutofill";

let observer: MutationObserver | undefined;
afterEach(() => {
  observer?.disconnect();
  document.body.innerHTML = "";
});
const tick = () => new Promise((r) => setTimeout(r, 0));

it("keeps password managers off the settings fields, and on the person's own sign-in", async () => {
  document.body.innerHTML = `<input id="user" value='"root"'><form data-own-sign-in="true"><input id="me" autocomplete="username"></form>`;
  observer = keepPasswordManagersOut();
  const user = document.getElementById("user")!;
  expect(user.getAttribute("data-protonpass-ignore")).toBe("true");
  expect(user.getAttribute("data-1p-ignore")).toBe("true");
  expect(user.getAttribute("autocomplete")).toBe("off");
  expect(document.getElementById("me")!.hasAttribute("data-protonpass-ignore")).toBe(false);

  // fields added later (a component's settings panel), passwords and text areas included
  document.body.insertAdjacentHTML("beforeend", `<div><input id="pw" type="password" autocomplete="new-password"><textarea id="sql"></textarea><input id="tick" type="checkbox"></div>`);
  await tick();
  expect(document.getElementById("pw")!.getAttribute("data-bwignore")).toBe("true");
  expect(document.getElementById("sql")!.getAttribute("data-lpignore")).toBe("true");
  expect(document.getElementById("tick")!.hasAttribute("data-1p-ignore")).toBe(false);
});
