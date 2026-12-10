import { atom } from 'jotai';

export type ProxySortMode = 'natural' | 'name' | 'latency';

export const proxySearchAtom = atom<string>('');
export const proxySortAtom = atom<ProxySortMode>('natural');
export const hideUnavailableProxiesAtom = atom<boolean>(false);

// Persistent fold state by key ("drawer:<name>", "<groupName>", "provider:<name>")
export const expandedProxyKeysAtom = atom<Record<string, boolean>>({});

// Ephemeral collapse overrides while searching
export const searchCollapsedKeysAtom = atom<Record<string, boolean>>({});

// Active tab key in FlClash Tab View ("<groupName>", "drawer:<name>", or "__providers__")
export const activeProxyTabKeyAtom = atom<string | null>(null);

// Active sub-group selected inside each [tag] drawer tab
export const activeDrawerGroupMapAtom = atom<Record<string, string>>({});
