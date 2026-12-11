import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import styles from './ActionBar.module.css';

export default function ActionBar({ gameState, onAction, disabled }) {
  const { t } = useTranslation(['common', 'game']);
  const [draftRaise, setDraftRaise] = useState({ key: '', value: 0 });

  if (!gameState || disabled) {
    return <div className={styles.bar}><span className={styles.waiting}>{t('game:waitingPlayers')}</span></div>;
  }

  const currentBet = gameState.currentBet || 0;
  const self = gameState.players?.find(p => p.seatId === gameState.currentPlayerId);
  const selfChips = self?.chips ?? 0;
  const selfContrib = self?.roundContribution ?? 0;
  const toCall = Math.max(0, currentBet - selfContrib);
  const canCheck = toCall === 0;
  const maxTarget = selfContrib + selfChips;
  const rawMinRaise = currentBet > 0 ? currentBet * 2 : 10;
  const canRaise = selfChips > toCall && maxTarget > currentBet;
  const minRaise = canRaise ? Math.min(rawMinRaise, maxTarget) : maxTarget;

  const turnKey = `${gameState.gameId || ''}:${gameState.phase || ''}:${currentBet}`;
  const rawValue = draftRaise.key === turnKey ? draftRaise.value : minRaise;
  const clampedRaise = Math.min(Math.max(rawValue || minRaise, minRaise), maxTarget);

  const handleRaiseChange = (next) => {
    setDraftRaise({ key: turnKey, value: Number(next) || 0 });
  };

  const handleRaise = () => {
    const amount = Math.min(Math.max(minRaise, clampedRaise), maxTarget);
    onAction(currentBet === 0 ? 'BET' : 'RAISE', amount);
  };

  return (
    <div className={styles.bar}>
      <button className={`${styles.btn} ${styles.fold}`} onClick={() => onAction('FOLD', 0)}>
        {t('common:fold')}
      </button>
      {canCheck ? (
        <button className={`${styles.btn} ${styles.check}`} onClick={() => onAction('CHECK', 0)}>
          {t('common:check')}
        </button>
      ) : (
        <button className={`${styles.btn} ${styles.call}`} onClick={() => onAction('CALL', 0)}>
          {t('common:call')} ${Math.min(toCall, selfChips)}
        </button>
      )}
      {canRaise && (
        <div className={styles.raiseGroup}>
          <input
            type="range"
            min={minRaise}
            max={maxTarget}
            value={clampedRaise}
            onChange={e => handleRaiseChange(e.target.value)}
            className={styles.slider}
          />
          <input
            type="number"
            min={minRaise}
            max={maxTarget}
            value={clampedRaise}
            onChange={e => handleRaiseChange(e.target.value)}
            className={styles.amountInput}
          />
          <button className={`${styles.btn} ${styles.raise}`} onClick={handleRaise}>
            {t('common:raise')}
          </button>
        </div>
      )}
      <button className={`${styles.btn} ${styles.allin}`} onClick={() => onAction('ALL_IN', 0)}>
        {t('common:allIn')}
      </button>
    </div>
  );
}
