import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { usePlayerStats } from '../hooks/usePlayerStats';
import { classifyPlayerStyle, formatPercent } from '../utils/playerStyle';
import styles from './Profile.module.css';

export default function Profile({ playerId, onBack }) {
  const { t } = useTranslation(['profile', 'common']);
  const [selectedWindow, setSelectedWindow] = useState('allTime');
  const { stats, style } = usePlayerStats(playerId, selectedWindow);

  const timeLabels = {
    allTime: t('profile:timeAll'),
    recent: t('profile:timeRecent'),
    session: t('profile:timeSession'),
  };

  if (!stats) {
    return (
      <div className={styles.profilePage}>
        <header className={styles.topBar}>
          <button className={styles.backBtn} onClick={onBack}>{t('common:back')}</button>
          <div className={styles.brand}><span>♠</span> TexasMind</div>
          <div className={styles.userPill}><span className={styles.dot} />{playerId}</div>
        </header>
        <div className={styles.container}>
          <div className={styles.empty}>{t('profile:noData')}</div>
        </div>
      </div>
    );
  }

  const pub = stats.publicStats || {};
  const priv = stats.privateStats || {};
  const styleInfo = style ? classifyPlayerStyle(pub.vpip || 0, pub.pfr || 0) : null;

  const handsForWindow = selectedWindow === 'recent'
    ? (stats.recentHands ?? 0)
    : selectedWindow === 'session'
      ? (stats.sessionHands ?? 0)
      : (stats.allTimeHands ?? 0);

  const statCards = [
    { label: 'VPIP', sub: 'Voluntarily Put In Pot', value: formatPercent(pub.vpip || 0), pct: Math.min(100, (pub.vpip || 0) * 100), quality: getVpipQuality(pub.vpip) },
    { label: 'PFR', sub: 'Pre-Flop Raise', value: formatPercent(pub.pfr || 0), pct: Math.min(100, (pub.pfr || 0) * 100), quality: 'good' },
    { label: '3Bet', sub: '3-Bet Frequency', value: formatPercent(priv.threeBet || 0), pct: Math.min(100, (priv.threeBet || 0) * 100), quality: 'avg' },
    { label: 'AF', sub: 'Aggression Factor', value: Number(priv.af ?? 0).toFixed(2), pct: Math.min(100, ((priv.af || 0) / 4) * 100), quality: getAfQuality(priv.af) },
    { label: 'WTSD', sub: 'Went to Showdown', value: formatPercent(priv.wtsd || 0), pct: Math.min(100, (priv.wtsd || 0) * 100), quality: 'good' },
    { label: 'W$SD', sub: 'Won $ at Showdown', value: formatPercent(priv.wsd || 0), pct: Math.min(100, (priv.wsd || 0) * 100), quality: getWsdQuality(priv.wsd) },
    { label: 'Fold to CB', sub: 'Flop Continuation Bet', value: formatPercent(priv.foldToCbet || 0), pct: Math.min(100, (priv.foldToCbet || 0) * 100), quality: 'avg' },
    { label: t('profile:totalHands'), sub: 'Tracked Sample', value: handsForWindow, pct: Math.min(100, (handsForWindow / 500) * 100), quality: 'good' },
  ];

  const qualityLabel = { good: 'Optimal', avg: 'Balanced', bad: 'Review' };

  return (
    <div className={styles.profilePage}>
      <header className={styles.topBar}>
        <button className={styles.backBtn} onClick={onBack}>{t('common:back')}</button>
        <div className={styles.brand}><span>♠</span> TexasMind</div>
        <div className={styles.userPill}><span className={styles.dot} />{stats.displayName || playerId}</div>
      </header>

      <div className={styles.container}>
        <section className={styles.heroCard}>
          <div className={styles.heroLeft}>
            <div className={styles.avatar}>
              {(stats.displayName || playerId || '?').slice(0, 1).toUpperCase()}
              <span className={styles.avatarDot} />
            </div>
            <div>
              <h1 className={styles.playerName}>{stats.displayName || playerId}</h1>
              {styleInfo && (
                <div className={styles.styleBadge}>
                  {styleInfo.name} · {styleInfo.desc}
                </div>
              )}
            </div>
          </div>

          <div className={styles.windowTabs}>
            {['allTime', 'recent', 'session'].map(w => (
              <button
                key={w}
                className={`${styles.tab} ${selectedWindow === w ? styles.active : ''}`}
                onClick={() => setSelectedWindow(w)}
              >
                {timeLabels[w]}
              </button>
            ))}
          </div>
        </section>

        <section className={styles.statsGrid}>
          {statCards.map(card => (
            <div key={card.label} className={styles.statCard}>
              <div className={styles.cardTop}>
                <div>
                  <div className={styles.statLabel}>{card.label}</div>
                  <div className={styles.statSub}>{card.sub}</div>
                </div>
                <span className={`${styles.badge} ${styles[card.quality]}`}>
                  {qualityLabel[card.quality]}
                </span>
              </div>
              <div className={styles.statValue}>{card.value}</div>
              <div className={styles.barTrack}>
                <div
                  className={`${styles.barFill} ${styles[card.quality]}`}
                  style={{ width: `${Math.max(6, card.pct)}%` }}
                />
              </div>
            </div>
          ))}
        </section>
      </div>
    </div>
  );
}

function getVpipQuality(v) { return !v ? 'avg' : v < 0.14 || v > 0.28 ? 'bad' : 'good'; }
function getAfQuality(v) { return !v ? 'avg' : v < 1.5 ? 'bad' : v > 2.0 ? 'good' : 'avg'; }
function getWsdQuality(v) { return !v ? 'avg' : v < 0.45 ? 'bad' : v > 0.55 ? 'good' : 'avg'; }
