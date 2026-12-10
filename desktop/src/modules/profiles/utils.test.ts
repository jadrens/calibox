import { describe, expect, it } from 'bun:test';
import { formatBytes as overviewFormatBytes } from '../overview/utils';
import {
  basenameWithoutExt,
  formatBytes,
  getProgressPercent,
  parseHeadersText,
} from './utils';

describe('profiles utils', () => {
  it('re-exports unified formatBytes from overview/utils', () => {
    expect(formatBytes).toBe(overviewFormatBytes);
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(-1)).toBe('—');
    expect(formatBytes(1024)).toBe('1.00 KB');
  });

  it('parses header lines ignoring blank and malformed lines', () => {
    const parsed = parseHeadersText(
      'User-Agent: clash.meta\n\ninvalidline\nX-Custom: foo:bar\r\n:emptyKey'
    );
    expect(parsed).toEqual({
      'User-Agent': 'clash.meta',
      'X-Custom': 'foo:bar',
    });
  });

  it('computes progress percent for stages and byte counts', () => {
    expect(
      getProgressPercent({
        profileId: 'p1',
        stage: 'done',
        downloadedBytes: 0,
        totalBytes: null,
        message: null,
      })
    ).toBe(100);
    expect(
      getProgressPercent({
        profileId: 'p1',
        stage: 'downloading',
        downloadedBytes: 50,
        totalBytes: 100,
        message: null,
      })
    ).toBe(40);
    expect(
      getProgressPercent({
        profileId: 'p1',
        stage: 'validating',
        downloadedBytes: 0,
        totalBytes: null,
        message: null,
      })
    ).toBe(75);
  });

  it('extracts basename without yaml/yml extension for POSIX and Windows paths', () => {
    expect(basenameWithoutExt('/tmp/configs/my-sub.yaml')).toBe('my-sub');
    expect(basenameWithoutExt('C:\\Users\\test\\clash.YML')).toBe('clash');
    expect(basenameWithoutExt('custom.conf')).toBe('custom.conf');
  });
});
