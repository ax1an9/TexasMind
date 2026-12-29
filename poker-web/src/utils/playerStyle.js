import i18n from '../i18n';

const STYLE_META = {
  'tight-passive': { emoji: '🪨', descKey: 'styleRock' },
  'tight-aggressive': { emoji: '🎯', descKey: 'styleTAG' },
  'medium-passive': { emoji: '📞', descKey: 'styleMediumPassive' },
  'medium-aggressive': { emoji: '🎯', descKey: 'styleMediumAggressive' },
  'loose-passive': { emoji: '📞', descKey: 'styleLoosePassive' },
  'loose-aggressive': { emoji: '🔥', descKey: 'styleLooseAggressive' },
};

export function formatPlayerStyle(serverStyle) {
  if (!serverStyle) return null;
  const key = `${serverStyle.tightness || ''}-${serverStyle.aggressiveness || ''}`;
  const meta = STYLE_META[key];
  if (!meta) {
    return {
      name: serverStyle.primaryStyle || 'Unknown',
      emoji: '❓',
      desc: i18n.t('profile:insufficientData'),
    };
  }
  return {
    name: serverStyle.primaryStyle || 'Unknown',
    emoji: meta.emoji,
    desc: i18n.t(`profile:${meta.descKey}`),
  };
}

export function formatPercent(value) {
  return (value * 100).toFixed(1) + '%';
}
