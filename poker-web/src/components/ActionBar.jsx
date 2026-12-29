import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import styles from './ActionBar.module.css';

export default function ActionBar({ gameState, actionRequired, userId, onAction, disabled }) {
  const { t } = useTranslation(['common', 'game']);
  const [draftRaise, setDraftRaise] = useState({ key: '', value: '' });

  if (!gameState || disabled) {
    return (
      <div className={styles.bar}>
        <div className={styles.waiting}>{t('game:waitingPlayers')}</div>
      </div>
    );
  }

  const currentBet = gameState.currentBet || 0;
  const totalPot = gameState.pot?.totalPot || 0;
  const self = gameState.players?.find(p => p.seatId === (userId || gameState.currentPlayerId));
  const selfChips = self?.chips ?? 0;
  const selfContrib = self?.roundContribution ?? 0;
  const toCall = Math.max(0, currentBet - selfContrib);
  const canCheck = toCall === 0;
  const isRaiseCapped = self?.canReopenRaise === false;
  const maxTarget = actionRequired?.maxAmount > 0 ? actionRequired.maxAmount : (selfContrib + selfChips);
  const fallbackMinRaise = currentBet > 0 ? currentBet * 2 : (gameState.bigBlind || 10);
  const serverMinRaise = actionRequired?.minAmount > 0 ? actionRequired.minAmount : fallbackMinRaise;
  const rawCanRaise = actionRequired?.validActions
    ? (actionRequired.validActions.includes('BET') || actionRequired.validActions.includes('RAISE'))
    : (selfChips > toCall && maxTarget > currentBet);
  const canRaise = !isRaiseCapped && rawCanRaise;
  const canAllIn = actionRequired?.validActions
    ? actionRequired.validActions.includes('ALL_IN') && (!isRaiseCapped || maxTarget <= currentBet)
    : (selfChips > 0 && (!isRaiseCapped || maxTarget <= currentBet));
  const minRaise = canRaise ? Math.min(serverMinRaise, maxTarget) : maxTarget;

  const turnKey = `${gameState.gameId || ''}:${gameState.phase || ''}:${currentBet}:${minRaise}`;
  const hasDraft = draftRaise.key === turnKey;
  const rawInputValue = hasDraft ? draftRaise.value : String(minRaise);
  const parsedDraft = Number(rawInputValue);
  const clampedRaise = Number.isFinite(parsedDraft) && rawInputValue !== ''
    ? Math.min(Math.max(Math.round(parsedDraft), minRaise), maxTarget)
    : minRaise;

  const setBoundedRaise = (next) => {
    const val = Math.min(Math.max(Math.round(Number(next) || minRaise), minRaise), maxTarget);
    setDraftRaise({ key: turnKey, value: String(val) });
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
      {isRaiseCapped && (
        <div className={styles.cappedHint} role="status">{t('game:actionCappedHint')}</div>
      )}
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
        {canAllIn && (
          <button className={`${styles.btn} ${styles.allin}`} onClick={() => onAction('ALL_IN', 0)}>
            {t('common:allIn')}
          </button>
        )}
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
            value={rawInputValue}
            onChange={e => setDraftRaise({ key: turnKey, value: e.target.value })}
            onBlur={() => setBoundedRaise(rawInputValue)}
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
