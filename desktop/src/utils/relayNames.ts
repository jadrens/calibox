import type { DialerInfo, ProxyItem } from '~/types/calibox';

/**
 * Relay & Group folding strictly per repository conventions:
 * - Group drawers fold ONLY on `[tag]`.
 * - Relay node variants fold ONLY on a non-empty trailing `{tag}` (`base{tag}`).
 *   No suffix guessing or migration branches.
 */

export interface SplitRelayName {
  base: string;
  tag: string | null;
}

const TRAILING_RELAY_TAG_RE = /^(.+)\{([^{}]+)\}$/;
const GROUP_TAG_RE = /^(.+?)\[([^[\]]+)\]$/;

export function splitRelayName(name: string): SplitRelayName {
  const trimmed = name.trim();
  const match = TRAILING_RELAY_TAG_RE.exec(trimmed);
  if (!match) {
    return { base: name, tag: null };
  }
  const base = match[1].trimEnd();
  const tag = match[2].trim();
  if (!base || !tag) {
    return { base: name, tag: null };
  }
  return { base, tag };
}

export interface ParsedGroupName {
  displayName: string;
  drawer: string | null;
}

export function parseGroupName(name: string): ParsedGroupName {
  const match = GROUP_TAG_RE.exec(name.trim());
  if (!match) {
    return { displayName: name, drawer: null };
  }
  const displayName = match[1].trim();
  const drawer = match[2].trim();
  if (!drawer) {
    return { displayName: name, drawer: null };
  }
  return { displayName: displayName || name, drawer };
}

export interface FoldedNodeGroup {
  key: string;
  base: string;
  primary: string;
  variants: Array<{ name: string; tag: string | null }>;
}

export function foldRelayNodes(names: string[]): FoldedNodeGroup[] {
  const order: string[] = [];
  const buckets = new Map<string, FoldedNodeGroup>();

  for (const name of names) {
    const { base, tag } = splitRelayName(name);
    const key = tag !== null ? base : name;
    let bucket = buckets.get(key);
    if (!bucket) {
      bucket = { key, base: tag !== null ? base : name, primary: name, variants: [] };
      buckets.set(key, bucket);
      order.push(key);
    }
    bucket.variants.push({ name, tag });
  }

  return order.map((k) => buckets.get(k)!);
}

/**
 * The node that this machine connects to first: the front hop of `name`, or `name` itself if it
 * connects directly. A relay may also be a node of its own, with another protocol than its siblings.
 */
export function firstHop(
  proxies: Record<string, ProxyItem>,
  dialers: Record<string, DialerInfo>,
  name: string,
): ProxyItem | undefined {
  const front = proxies[dialers[name]?.now ?? ''];
  return front && front.type !== 'Direct' ? front : proxies[name];
}
