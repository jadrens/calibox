import { expect, test } from 'bun:test';
import { keepsNativeMenu } from '~/app/contextMenu';

const at = (inField: boolean) => ({ closest: () => (inField ? {} : null) }) as unknown as EventTarget;

test('only text that can be edited or copied keeps the menu of the web view', () => {
  expect(keepsNativeMenu(at(false), '')).toBe(false);
  expect(keepsNativeMenu(null, '')).toBe(false);
  expect(keepsNativeMenu(at(true), '')).toBe(true);
  expect(keepsNativeMenu(at(false), 'a line of the log')).toBe(true);
});
