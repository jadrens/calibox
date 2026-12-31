import { describe, expect, it } from 'bun:test';
import type { ProxyItem, RuntimeWarning } from '~/types/calibox';
import {
  delayColor,
  formatDelayText,
  formatExpireDate,
  formatHumanWarning,
  formatProfileSource,
  formatLayer,
  formatNodeType,
  formatProxyType,
  formatRelativeUpdate,
  formatTunStackLabel,
  isPlaintextHttpUrl,
  isPrivateOrLoopbackHostname,
  isPublicPlaintextHttpUrl,
  orderProxyGroups,
  quotaBarColor,
  bestDelay,
  resolveDelay,
} from '~/utils/format';
import { translator } from '~/i18n';

const zh = translator('zh-CN');
const en = translator('en-US');

describe('format utilities', () => {
  it('formats TUN stack labels consistently across Chinese and English', () => {
    expect(formatTunStackLabel('smoltcp', zh)).toBe('用户态协议栈');
    expect(formatTunStackLabel('smoltcp', en)).toBe('Userspace stack');
    expect(formatTunStackLabel('mixed', en)).toBe('Mixed stack');
    expect(formatTunStackLabel('system', en)).toBe('System stack');
  });
  it('applies 200ms/500ms latency color thresholds and timeout labels', () => {
    expect(delayColor(null)).toBe('var(--on-surface-variant)');
    expect(delayColor(0)).toBe('var(--danger)');
    expect(delayColor(180)).toBe('var(--success)');
    expect(delayColor(200)).toBe('var(--success)');
    expect(delayColor(201)).toBe('var(--warning)');
    expect(delayColor(500)).toBe('var(--warning)');
    expect(delayColor(501)).toBe('var(--danger)');

    expect(formatDelayText(0, zh)).toBe('超时');
    expect(formatDelayText(0, en)).toBe('Timeout');
    expect(formatDelayText(128, zh)).toBe('128 ms');
  });

  it('formats relative update times and YYYY-MM-DD expiry dates', () => {
    const now = new Date('2026-12-26T12:00:00Z').getTime();
    const twoHoursAgo = new Date(now - 7200 * 1000).toISOString();
    expect(formatRelativeUpdate(twoHoursAgo, zh, now)).toBe('2 小时前更新');
    expect(formatRelativeUpdate(twoHoursAgo, en, now)).toBe('Updated 2 h ago');

    const expEpoch = Math.floor(new Date('2027-02-11T12:00:00Z').getTime() / 1000);
    expect(formatExpireDate(expEpoch, zh, now)).toBe('2027-02-11 到期');
    expect(formatExpireDate(expEpoch, en, now)).toBe('Expires 2027-02-11');
  });

  it('colors subscription and user quotas at >80% and >95%', () => {
    expect(quotaBarColor(50)).toBe('var(--primary)');
    expect(quotaBarColor(80)).toBe('var(--primary)');
    expect(quotaBarColor(85)).toBe('var(--warning)');
    expect(quotaBarColor(96)).toBe('var(--danger)');
  });

  it('translates proxy types and profile sources', () => {
    expect(formatProxyType('Selector', zh)).toBe('手动选择');
    expect(formatProxyType('URLTest', zh)).toBe('自动选择');
    expect(formatProfileSource('subscription', zh)).toBe('订阅');
    expect(formatProfileSource('local', zh)).toBe('本地');
  });

  it('labels nodes with their transport and layer', () => {
    expect(formatNodeType('VLESS', 'adtp-ftcp-tls', zh)).toBe('VLESS AFtls');
    expect(formatNodeType('LFP', 'adtp-udp-quic', zh)).toBe('LFP Aquic');
    expect(formatNodeType('VLESS', 'reality', zh)).toBe('VLESS reality');
    expect(formatNodeType('Tsubasa', 'faketcp-tls', zh)).toBe('Tsubasa Ftls');
    expect(formatNodeType('Hysteria2', undefined, zh)).toBe('Hysteria2');

    const node = { name: 'n', type: 'VLESS', udp: true };
    expect(formatLayer({ ...node, layer: 'l4ut' })).toBe('L4UT');
    expect(formatLayer({ ...node, layer: 'l4t', udp: false })).toBe('L4T');
    // An older core
    expect(formatLayer(node)).toBe('UDP');
    expect(formatLayer({ ...node, udp: false })).toBe('');
    expect(formatLayer({ ...node, all: [] })).toBe('');
    expect(formatLayer(undefined)).toBe('');
  });

  it('orders policy groups by GLOBAL.all and shows GLOBAL only in global mode', () => {
    const proxies: Record<string, ProxyItem> = {
      AI: { name: 'AI', type: 'Selector', all: ['DIRECT'], now: 'DIRECT' },
      Primary: { name: 'Primary', type: 'Selector', all: ['Auto'], now: 'Auto' },
      Auto: { name: 'Auto', type: 'URLTest', all: ['n1'], now: 'n1' },
      GLOBAL: {
        name: 'GLOBAL',
        type: 'Selector',
        all: ['Primary', 'Auto', 'AI', 'n1'],
        now: 'Primary',
      },
      n1: { name: 'n1', type: 'VLESS' },
    };

    const ruleOrdered = orderProxyGroups(proxies, 'rule').map((g) => g.name);
    expect(ruleOrdered).toEqual(['Primary', 'Auto', 'AI']);

    const globalOrdered = orderProxyGroups(proxies, 'global').map((g) => g.name);
    expect(globalOrdered).toEqual(['GLOBAL', 'Primary', 'Auto', 'AI']);
  });

  it('formats privilege warnings in plain language and hides Linux auth on Windows', () => {
    const warn: RuntimeWarning = {
      code: 'priv.tcp_cc.kernel_default',
      severity: 'warning',
      feature: 'tcp-congestion',
      target: 'inbound:vless',
      'required-caps': ['linux_tcp_cc'],
      action: 'kernel-default',
      message: "inbound 'vless' tcp-congestion degraded to kernel default",
    };
    const winFmt = formatHumanWarning(warn, 'windows', zh);
    expect(winFmt.canAuthorize).toBe(false);
    expect(winFmt.description.includes('linux_tcp_cc')).toBe(false);
    expect(winFmt.description.includes('kernel-default')).toBe(false);
  });

  it('follows nested groups to the node that is in use', () => {
    const item = (now?: string, delay?: number): ProxyItem => ({
      name: '',
      type: '',
      now,
      history: delay === undefined ? [] : [{ time: '', delay }],
    });
    const proxies = { a: item('b'), b: item('c'), c: item(undefined, 42), loop: item('loop') };
    expect(resolveDelay(proxies, 'a')).toBe(42);
    expect(resolveDelay(proxies, 'loop')).toBeNull();
  });

  it('shows the fastest result of several nodes', () => {
    const item = (delay?: number): ProxyItem => ({ name: '', type: '', history: delay === undefined ? [] : [{ time: '', delay }] });
    const proxies = { slow: item(300), fast: item(80), failed: item(0), untested: item() };
    expect(bestDelay(proxies, ['slow', 'untested', 'failed', 'fast'])).toBe(80);
    expect(bestDelay(proxies, ['failed', 'untested'])).toBe(0);
    expect(bestDelay(proxies, ['untested'])).toBeNull();
  });

  it('classifies plaintext HTTP URLs and private network hosts', () => {
    expect(isPlaintextHttpUrl('http://sub.example.com/profile.yaml')).toBe(true);
    expect(isPlaintextHttpUrl('HTTP://sub.example.com/profile.yaml')).toBe(true);
    expect(isPlaintextHttpUrl('https://sub.example.com/profile.yaml')).toBe(false);
    expect(isPlaintextHttpUrl('')).toBe(false);

    expect(isPrivateOrLoopbackHostname('localhost')).toBe(true);
    expect(isPrivateOrLoopbackHostname('127.0.0.1')).toBe(true);
    expect(isPrivateOrLoopbackHostname('192.168.1.20')).toBe(true);
    expect(isPrivateOrLoopbackHostname('10.0.0.5')).toBe(true);
    expect(isPrivateOrLoopbackHostname('172.16.0.1')).toBe(true);
    expect(isPrivateOrLoopbackHostname('[::1]')).toBe(true);
    expect(isPrivateOrLoopbackHostname('[fd00::1]')).toBe(true);
    expect(isPrivateOrLoopbackHostname('dav.example.com')).toBe(false);

    expect(isPublicPlaintextHttpUrl('http://dav.example.com/dav')).toBe(true);
    expect(isPublicPlaintextHttpUrl('https://dav.example.com/dav')).toBe(false);
    expect(isPublicPlaintextHttpUrl('http://192.168.1.20:8080/dav')).toBe(false);
    expect(isPublicPlaintextHttpUrl('http://localhost:8080/dav')).toBe(false);
    expect(isPublicPlaintextHttpUrl('http://[::1]:8080/dav')).toBe(false);
  });
});
