import { act, renderHook } from "@testing-library/react";
import { URL_TEXT_DELAY_MS, useUrlText } from "../useUrlText";

describe("useUrlText", () => {
  beforeEach(() => jest.useFakeTimers());
  afterEach(() => jest.useRealTimers());

  function setUp(initialUrl = "") {
    const writeUrl = jest.fn();
    const hook = renderHook(({ url }) => useUrlText(url, writeUrl), { initialProps: { url: initialUrl } });
    return { writeUrl, ...hook };
  }

  it("starts from the URL", () => {
    const { result } = setUp("#4");

    expect(result.current[0]).toBe("#4");
  });

  it("shows typing at once and writes the URL once typing pauses", () => {
    const { result, writeUrl } = setUp();

    act(() => result.current[1]("a"));
    act(() => result.current[1]("ab"));

    expect(result.current[0]).toBe("ab");
    expect(writeUrl).not.toHaveBeenCalled();

    act(() => jest.advanceTimersByTime(URL_TEXT_DELAY_MS));

    expect(writeUrl).toHaveBeenCalledTimes(1);
    expect(writeUrl).toHaveBeenCalledWith("ab");
  });

  it("keeps what's typed when the URL catches up with an earlier write", () => {
    const { result, writeUrl, rerender } = setUp();

    act(() => result.current[1]("ab"));
    act(() => jest.advanceTimersByTime(URL_TEXT_DELAY_MS));
    act(() => result.current[1]("abc"));
    rerender({ url: "ab" });

    expect(result.current[0]).toBe("abc");
    act(() => jest.advanceTimersByTime(URL_TEXT_DELAY_MS));
    expect(writeUrl).toHaveBeenLastCalledWith("abc");
  });

  it("writes with the latest writer, so a URL change made while typing isn't undone", () => {
    const first = jest.fn();
    const latest = jest.fn();
    const { result, rerender } = renderHook(({ write }) => useUrlText("", write), { initialProps: { write: first } });

    act(() => result.current[1]("ab"));
    // Another filter changed the URL, so the writer now builds on the new URL.
    rerender({ write: latest });
    act(() => jest.advanceTimersByTime(URL_TEXT_DELAY_MS));

    expect(first).not.toHaveBeenCalled();
    expect(latest).toHaveBeenCalledWith("ab");
  });

  it("takes a value put in the URL from elsewhere, and drops the pending write", () => {
    const { result, writeUrl, rerender } = setUp("old");

    act(() => result.current[1]("typed"));
    rerender({ url: "" });

    expect(result.current[0]).toBe("");
    act(() => jest.advanceTimersByTime(URL_TEXT_DELAY_MS));
    expect(writeUrl).not.toHaveBeenCalled();
  });
});
