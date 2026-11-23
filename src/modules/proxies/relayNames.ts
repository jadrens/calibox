const RELAY_NAME_RE = /^([^{}\r\n]+)\{([^{}\r\n]+)\}$/;
const DRAWER_NAME_RE = /^(.*\S)\s*\[([^[\]]+)\]$/;

export interface ParsedRelayName {
  base: string;
  tag: string;
}

export function parseRelayName(name: string): ParsedRelayName | null {
  if (!name.endsWith('}')) return null;
  const match = RELAY_NAME_RE.exec(name);
  if (!match || !match[1].trim() || !match[2].trim()) return null;
  return { base: match[1], tag: match[2] };
}

export interface ParsedDrawerName {
  drawer: string;
  label: string;
}

export function parseDrawerName(name: string): ParsedDrawerName | null {
  const match = DRAWER_NAME_RE.exec(name);
  if (!match) return null;
  const drawer = match[2].trim();
  if (!drawer) return null;
  return { drawer, label: match[1] };
}

/**
 * Groups `{tag}` variants under their exact `base` only when `base` is present in `names`.
 * Variants whose base is absent remain standalone entries.
 */
export function groupRelayVariants(names: string[]): Map<string, string[]> {
  const present = new Set(names);
  const variants = new Map<string, string[]>();
  for (const name of names) {
    const parsed = parseRelayName(name);
    if (parsed && present.has(parsed.base)) {
      const list = variants.get(parsed.base);
      if (list) {
        list.push(name);
      } else {
        variants.set(parsed.base, [name]);
      }
    }
  }
  return variants;
}
