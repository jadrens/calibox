import { useId } from 'react';
import type { IconType } from 'react-icons';
import { FcGoogle } from 'react-icons/fc';
import {
  LuBan,
  LuBot,
  LuBriefcase,
  LuCloud,
  LuCode,
  LuDownload,
  LuGamepad2,
  LuGauge,
  LuGlobe,
  LuGraduationCap,
  LuHouse,
  LuLayoutGrid,
  LuLifeBuoy,
  LuMessageCircle,
  LuMusic,
  LuNewspaper,
  LuPhoneCall,
  LuScale,
  LuShieldAlert,
  LuShoppingCart,
  LuSparkles,
  LuTv,
  LuVideo,
  LuWaypoints,
} from 'react-icons/lu';
import {
  SiAnthropic,
  SiApple,
  SiBilibili,
  SiBitcoin,
  SiClaude,
  SiCloudflare,
  SiDiscord,
  SiDocker,
  SiEmby,
  SiEpicgames,
  SiFacebook,
  SiGithub,
  SiHbo,
  SiHuggingface,
  SiInstagram,
  SiJellyfin,
  SiLine,
  SiMeta,
  SiMistralai,
  SiNetflix,
  SiNotion,
  SiNpm,
  SiNvidia,
  SiOpenai,
  SiPaypal,
  SiPerplexity,
  SiPixiv,
  SiPlaystation,
  SiPlex,
  SiQq,
  SiReddit,
  SiSignal,
  SiSlack,
  SiSpeedtest,
  SiSpotify,
  SiSteam,
  SiTelegram,
  SiTiktok,
  SiTwitch,
  SiWechat,
  SiWhatsapp,
  SiX,
  SiYoutube,
  SiZoom,
} from 'react-icons/si';

type GroupIconComponent = (props: { size: number }) => React.ReactElement;

const MONO = 'var(--on-surface)';

function tint(Icon: IconType, color: string): GroupIconComponent {
  return ({ size }) => <Icon size={size} color={color} />;
}

function MicrosoftIcon({ size }: { size: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden>
      <path fill="#F25022" d="M1 1h10.5v10.5H1z" />
      <path fill="#7FBA00" d="M12.5 1H23v10.5H12.5z" />
      <path fill="#00A4EF" d="M1 12.5h10.5V23H1z" />
      <path fill="#FFB900" d="M12.5 12.5H23V23H12.5z" />
    </svg>
  );
}

const GEMINI_PATH =
  'M11.04 19.32Q12 21.51 12 24q0-2.49.93-4.68.96-2.19 2.58-3.81t3.81-2.55Q21.51 12 24 12q-2.49 0-4.68-.93a12.3 12.3 0 0 1-3.81-2.58 12.3 12.3 0 0 1-2.58-3.81Q12 2.49 12 0q0 2.49-.96 4.68-.93 2.19-2.55 3.81a12.3 12.3 0 0 1-3.81 2.58Q2.49 12 0 12q2.49 0 4.68.96 2.19.93 3.81 2.55t2.55 3.81';

function GeminiIcon({ size }: { size: number }) {
  const id = useId();
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden>
      <defs>
        <linearGradient id={id} x1="0" y1="24" x2="24" y2="0" gradientUnits="userSpaceOnUse">
          <stop offset="0" stopColor="#4796E3" />
          <stop offset="0.5" stopColor="#9177C7" />
          <stop offset="1" stopColor="#CA6673" />
        </linearGradient>
      </defs>
      <path fill={`url(#${id})`} d={GEMINI_PATH} />
    </svg>
  );
}

function GoogleIcon({ size }: { size: number }) {
  return <FcGoogle size={size} />;
}

const ICONS: [RegExp, GroupIconComponent][] = [
  [/^anthropic/i, tint(SiAnthropic, MONO)],
  [/^claude/i, tint(SiClaude, '#D97757')],
  [/^(openai|chatgpt)/i, tint(SiOpenai, MONO)],
  [/^gemini/i, GeminiIcon],
  [/^(grok|xai)\b/i, tint(LuBot, MONO)],
  [/^(cognition|devin)\b/i, tint(LuBot, '#6366F1')],
  [/^perplexity/i, tint(SiPerplexity, '#1FB8CD')],
  [/^mistral/i, tint(SiMistralai, '#FA520F')],
  [/^(huggingface|hf)\b/i, tint(SiHuggingface, '#FFB000')],
  [/^notion/i, tint(SiNotion, MONO)],
  [/^google/i, GoogleIcon],
  [/^apple/i, tint(SiApple, MONO)],
  [/^microsoft/i, MicrosoftIcon],
  [/^meta\b/i, tint(SiMeta, '#0082FB')],
  [/^github/i, tint(SiGithub, MONO)],
  [/^telegram/i, tint(SiTelegram, '#26A5E4')],
  [/^whatsapp/i, tint(SiWhatsapp, '#25D366')],
  [/^(x|twitter)\b/i, tint(SiX, MONO)],
  [/^reddit/i, tint(SiReddit, '#FF4500')],
  [/^discord/i, tint(SiDiscord, '#5865F2')],
  [/^tiktok/i, tint(SiTiktok, MONO)],
  [/^pixiv/i, tint(SiPixiv, '#0096FA')],
  [/^youtube/i, tint(SiYoutube, '#FF0000')],
  [/^netflix/i, tint(SiNetflix, '#E50914')],
  [/^twitch/i, tint(SiTwitch, '#9146FF')],
  [/^(instagram|ig)\b/i, tint(SiInstagram, '#E4405F')],
  [/^(facebook|fb)\b/i, tint(SiFacebook, '#0866FF')],
  [/^signal/i, tint(SiSignal, '#3A76F0')],
  [/^line\b/i, tint(SiLine, '#06C755')],
  [/^(wechat|weixin)/i, tint(SiWechat, '#07C160')],
  [/^qq\b/i, tint(SiQq, '#1EBAFC')],
  [/^zoom/i, tint(SiZoom, '#0B5CFF')],
  [/^slack/i, tint(SiSlack, '#E01E5A')],
  [/^spotify/i, tint(SiSpotify, '#1DB954')],
  [/^(bilibili|b站)/i, tint(SiBilibili, '#00A1D6')],
  [/^(hbo|max)\b/i, tint(SiHbo, MONO)],
  [/^emby/i, tint(SiEmby, '#52B54B')],
  [/^jellyfin/i, tint(SiJellyfin, '#AA5CC3')],
  [/^plex/i, tint(SiPlex, '#EBAF00')],
  [/^steam/i, tint(SiSteam, MONO)],
  [/^epic/i, tint(SiEpicgames, MONO)],
  [/^(playstation|psn)\b/i, tint(SiPlaystation, '#0070D1')],
  [/^paypal/i, tint(SiPaypal, '#0070E0')],
  [/^speedtest/i, tint(SiSpeedtest, MONO)],
  [/^docker/i, tint(SiDocker, '#2496ED')],
  [/^npm\b/i, tint(SiNpm, '#CB3837')],
  [/^cloudflare/i, tint(SiCloudflare, '#F38020')],
  [/^nvidia/i, tint(SiNvidia, '#76B900')],
  [/^bahamut/i, tint(LuGamepad2, '#00B0B6')],
  [/^(ai\b|otherai)/i, tint(LuSparkles, '#8B5CF6')],
  [/^stream/i, tint(LuTv, '#EC4899')],
  [/^social/i, tint(LuMessageCircle, '#3B82F6')],
  [/^crypto/i, tint(SiBitcoin, '#F7931A')],
  [/^ads/i, tint(LuBan, '#EF4444')],
  [/^(censer|gfw)/i, tint(LuShieldAlert, '#F59E0B')],
  [/^(download|cdn-gb-down)/i, tint(LuDownload, '#10B981')],
  [/^fallback/i, tint(LuLifeBuoy, '#F97316')],
  [/^load\b/i, tint(LuScale, '#14B8A6')],
  [/^global$/i, tint(LuGlobe, '#0EA5E9')],
  [/^(dev|code|coding)\b/i, tint(LuCode, '#0EA5E9')],
  [/^(home|lan|local|intranet)\b/i, tint(LuHouse, '#F59E0B')],
  [/^(stun|voip|call|webrtc)\b/i, tint(LuPhoneCall, '#10B981')],
  [/^games?\b|^gaming/i, tint(LuGamepad2, '#8B5CF6')],
  [/^music/i, tint(LuMusic, '#EC4899')],
  [/^(video|media)\b/i, tint(LuVideo, '#EF4444')],
  [/^news/i, tint(LuNewspaper, '#64748B')],
  [/^(edu|school|scholar)/i, tint(LuGraduationCap, '#3B82F6')],
  [/^(work|office)\b/i, tint(LuBriefcase, '#A16207')],
  [/^cloud\b/i, tint(LuCloud, '#38BDF8')],
  [/^(shop|shopping)\b/i, tint(LuShoppingCart, '#F97316')],
  [/(^|[-_ ])apps?\b/i, tint(LuLayoutGrid, '#6366F1')],
  [/^(谷歌|谷歌服务)/, GoogleIcon],
  [/^微软/, MicrosoftIcon],
  [/^苹果/, tint(SiApple, MONO)],
  [/^(电报|tg)\b|^电报/i, tint(SiTelegram, '#26A5E4')],
  [/^(人工智能|智能助手)/, tint(LuSparkles, '#8B5CF6')],
  [/流媒体/, tint(LuTv, '#EC4899')],
  [/^(广告|拦截)/, tint(LuBan, '#EF4444')],
  [/^游戏/, tint(LuGamepad2, '#8B5CF6')],
  [/^故障/, tint(LuLifeBuoy, '#F97316')],
  [/^负载/, tint(LuScale, '#14B8A6')],
  [/^(自动|auto)/i, tint(LuGauge, '#0EA5E9')],
];

const DefaultIcon = tint(LuWaypoints, 'var(--on-surface-variant)');
const cache = new Map<string, GroupIconComponent | null>();

export function brandIcon(name: string): GroupIconComponent | null {
  let icon = cache.get(name);
  if (icon === undefined) {
    icon = ICONS.find(([re]) => re.test(name))?.[1] ?? null;
    if (cache.size >= 4096) cache.clear();
    cache.set(name, icon);
  }
  return icon;
}

export { DefaultIcon as DefaultGroupIcon };
