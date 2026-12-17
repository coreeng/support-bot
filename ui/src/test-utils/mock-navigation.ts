/**
 * Shared jest mock for `next/navigation`, backed by one URL that every component reads.
 *
 * Unlike `mock-url-params`, it lets the real `useUrlParams` run, so a test sees what the app does: each hook builds its
 * next URL from the URL it last rendered with, and two writes in the same render overwrite each other.
 *
 * Usage in a test file, by a relative path, because `jest.requireActual` in a mock factory doesn't resolve the `@/`
 * alias:
 * ```ts
 * import { mockUrl, setMockUrl } from "../../test-utils/mock-navigation";
 *
 * jest.mock("next/navigation", () => jest.requireActual("../../test-utils/mock-navigation").mockNavigation);
 *
 * beforeEach(() => setMockUrl(""));
 * ```
 */

import { useMemo, useSyncExternalStore } from "react";

let search = "";
const listeners = new Set<() => void>();

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

/** Sets the URL's query string, as a link or a browser navigation would, and re-renders whoever reads it. */
export function setMockUrl(query: string): void {
  search = query.replace(/^\?/, "");
  listeners.forEach((listener) => listener());
}

/** The URL's current query parameters. */
export function mockUrl(): URLSearchParams {
  return new URLSearchParams(search);
}

const router = {
  replace: (href: string) => setMockUrl(href.split("?")[1] ?? ""),
  push: (href: string) => setMockUrl(href.split("?")[1] ?? ""),
  refresh: () => {},
  back: () => {},
  forward: () => {},
  prefetch: () => {},
};

export const mockNavigation = {
  useRouter: () => router,
  usePathname: () => "/",
  useSearchParams: () => {
    const query = useSyncExternalStore(subscribe, () => search);
    return useMemo(() => new URLSearchParams(query), [query]);
  },
};
