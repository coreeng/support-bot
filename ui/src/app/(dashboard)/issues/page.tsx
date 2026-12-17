import { redirect } from "next/navigation";

type SearchParams = Record<string, string | string[] | undefined>;

/** Issues are a tab on the home page; keep links to /issues working by forwarding them there with the tab open. */
export default async function Issues({ searchParams }: { searchParams: Promise<SearchParams> }) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(await searchParams)) {
    if (value === undefined || key === "tab") continue;
    for (const item of Array.isArray(value) ? value : [value]) {
      params.append(key, item);
    }
  }
  params.set("tab", "issues");
  redirect(`/?${params}`);
}
