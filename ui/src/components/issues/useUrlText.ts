"use client";

import { useCallback, useEffect, useRef, useState } from "react";

/** How long typing pauses before the text reaches the URL, so each key press doesn't navigate. */
export const URL_TEXT_DELAY_MS = 300;

/**
 * Text typed in a box and kept in the URL, so it can be shared. It shows at once and reaches the URL after a pause in
 * typing. When the URL's value changes from elsewhere, such as by following a link to the page again, the box takes
 * that value; the URL catching up with this box's own writes doesn't change what's typed.
 *
 * The pause ends with the latest `writeUrl`, which builds on the URL as it is then, so a filter or date changed while
 * typing isn't undone.
 */
export function useUrlText(urlValue: string, writeUrl: (value: string) => void): [string, (value: string) => void] {
  const [text, setText] = useState(urlValue);
  const lastWrittenRef = useRef(urlValue);
  const timerRef = useRef<number | undefined>(undefined);
  const writeUrlRef = useRef(writeUrl);

  useEffect(() => {
    writeUrlRef.current = writeUrl;
  }, [writeUrl]);

  const change = useCallback((value: string) => {
    setText(value);
    window.clearTimeout(timerRef.current);
    timerRef.current = window.setTimeout(() => {
      lastWrittenRef.current = value;
      writeUrlRef.current(value);
    }, URL_TEXT_DELAY_MS);
  }, []);

  useEffect(() => {
    if (urlValue === lastWrittenRef.current) return;
    lastWrittenRef.current = urlValue;
    window.clearTimeout(timerRef.current);
    // eslint-disable-next-line react-hooks/set-state-in-effect
    setText(urlValue);
  }, [urlValue]);

  useEffect(() => () => window.clearTimeout(timerRef.current), []);

  return [text, change];
}
