import { atomWithStorage } from 'jotai/utils';
import type { NodeSort } from '~/utils/nodeList';

const saved = <T>(key: string, initial: T) => atomWithStorage<T>(`calibox.nodes.${key}`, initial, undefined, { getOnInit: true });

export const openGroupsAtom = saved<string[]>('open', []);
export const nodeSortAtom = saved<NodeSort>('sort', 'default');
export const hideFailedAtom = saved('hideFailed', false);
