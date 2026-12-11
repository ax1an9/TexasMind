import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import styles from './ActionBar.module.css';

export default function ActionBar({ gameState, onAction, disabled }) {
  const { t } = useTranslation(['common', 'game']);
  const [draftRaise, setDraftRaise] = useState({ key: '', value: 0 });

  if (!gameState || disabled) {
    return (
      <div className={styles.bar}>
        <div className={styles.waiting}>{t('game:waitingPlayers')}</div>
      </div>
    );
  }

  const currentBet = gameState.currentBet || 0;
  const totalPot = gameState.pot?.totalPot || 0;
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

  const setBoundedRaise = (next) => {
    const val = Math.min(Math.max(Math.round(Number(next) || minRaise), minRaise), maxTarget);
    setDraftRaise({ key: turnKey, value: val });
  };

  const handleRaise = () => {
    const amount = Math.min(Math.max(minRaise, clampedRaise), maxTarget);
    onAction(currentBet === 0 ? 'BET' : 'RAISE', amount);
  };

  const presets = [
    { label: '1/2 Pot', value: Math.max(minRaise, Math.round(currentBet + totalPot * 0.5)) },
    { label: 'Pot', value: Math.max(minRaise, currentBet + totalPot) },
    { label: '2x', value: Math.max(minRaise, currentBet > 0 ? currentBet * 2 : minRaise * 2) },
    { label: 'Max', value: maxTarget },
  ];

  return (
    <div className={styles.bar}>
      <div className={styles.actionsRow}>
        <button className={`${styles.btn} ${styles.fold}`} onClick={() => onAction('FOLD', 0)}>
          {t('common:fold')}
        </button>
        {canCheck ? (
          <button className={`${styles.btn} ${styles.call}`} onClick={() => onAction('CHECK', 0)}>
            {t('common:check')}
          </button>
        ) : (
          <button className={`${styles.btn} ${styles.call}`} onClick={() => onAction('CALL', 0)}>
            {t('common:call')} ${Math.min(toCall, selfChips)}
          </button>
        )}
        {canRaise && (
          <button className={`${styles.btn} ${styles.raise}`} onClick={handleRaise}>
            {currentBet === 0 ? t('common:bet') : t('common:raise')} ${clampedRaise}
          </button>
        )}
        <button className={`${styles.btn} ${styles.allin}`} onClick={() => onAction('ALL_IN', 0)}>
          {t('common:allIn')}
        </button>
      </div>

      {canRaise && (
        <div className={styles.sizingRow}>
          <input
            type="range"
            min={minRaise}
            max={maxTarget}
            value={clampedRaise}
            onChange={e => setBoundedRaise(e.target.value)}
            className={styles.slider}
          />
          <input
            type="number"
            min={minRaise}
            max={maxTarget}
            value={clampedRaise}
            onChange={e => setDraftRaise({ key: turnKey, value: Number(e.target.value) || 0 })}
            className={styles.amountInput}
          />
        </div>
      )}

      {canRaise && (
        <div className={styles.presetsRow}>
          {presets.map((p) => (
            <button
              key={p.label}
              type="button"
              className={styles.presetChip}
              onClick={() => setBoundedRaise(p.value)}
            >
              {p.label}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
