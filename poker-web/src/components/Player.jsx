import { useTranslation } from 'react-i18next';
import Card from './Card';
import PlayerHUD from './PlayerHUD';
import { getAgentLabel } from '../utils/agentLabels';
import styles from './Player.module.css';

export default function Player({ player, isCurrentPlayer, isSelf }) {
  const { t } = useTranslation(['common', 'game']);

  if (!player) return null;

  const stateLabel = player.folded ? t('common:folded')
    : player.allIn ? t('common:allInStatus')
    : isCurrentPlayer ? t('common:thinking')
    : '';

  const cards = player.holeCards && player.holeCards.length > 0
    ? player.holeCards
    : (player.folded ? [] : [{ hidden: true }, { hidden: true }]);

  return (
    <div
      className={`${styles.pod} ${isCurrentPlayer ? styles.active : ''} ${player.folded ? styles.folded : ''} ${player.disconnected ? styles.disconnected : ''}`}
    >
      <div className={styles.cardsBehind}>
        {cards.map((c, idx) => (
          <Card
            key={idx}
            rank={c.rank}
            suit={c.suit}
            hidden={Boolean(c.hidden)}
            size="sm"
          />
        ))}
      </div>

      <div className={styles.body}>
        <div className={styles.topRow}>
          <span className={styles.name}>{player.seatId}</span>
          {player.disconnected && (
            <span className={styles.badgeDisconnected}>{t('game:reconnectingBadge')}</span>
          )}
          {player.agentType && (
            <span className={player.agentType === 'react' ? styles.badgeReact : styles.badgeSimple}>
              {getAgentLabel(player.agentType)}
            </span>
          )}
        </div>

        <div className={styles.chipsRow}>
          <span className={styles.chips}>${player.chips}</span>
          {player.roundContribution > 0 && (
            <span className={styles.betPill}>{t('common:bet')} ${player.roundContribution}</span>
          )}
        </div>

        {stateLabel && <div className={styles.stateLabel}>{stateLabel}</div>}
        {player.handRankDisplay && <div className={styles.handRank}>{player.handRankDisplay}</div>}

        {!player.agentType && <PlayerHUD playerId={player.seatId} isSelf={isSelf} />}
      </div>
    </div>
  );
}
