import { useTranslation } from 'react-i18next';
import { getAgentLabel } from '../utils/agentLabels';
import styles from './DecisionTraceCard.module.css';

export default function DecisionTraceCard({ decision, compact = false }) {
  const { t } = useTranslation(['common']);
  if (!decision) return null;

  const agentType = decision.agentType || decision.executionPath || 'ai';
  const metrics = decision.metrics;
  const candidates = decision.candidates || [];
  const text = decision.summary || decision.reasoning;

  return (
    <div className={`${styles.card} ${compact ? styles.compact : ''}`}>
      <div className={styles.header}>
        <span className={styles.seat}>{decision.seatId}</span>
        {decision.actionType && (
          <span className={styles.action}>
            {decision.phase ? `[${decision.phase}] ` : ''}
            {decision.actionType}
            {decision.amount > 0 ? ` $${decision.amount}` : ''}
          </span>
        )}
        <span className={`${styles.badge} ${styles[`badge_${agentType}`] || ''}`}>
          {getAgentLabel(agentType)}
          {decision.latencyMs > 0 ? ` · ${decision.latencyMs}ms` : ''}
        </span>
      </div>

      {metrics && (
        <div className={styles.metricsRow}>
          {metrics.equity != null && (
            <span className={styles.metricPill}>
              {t('common:metricEquity')} {(metrics.equity * 100).toFixed(1)}%
            </span>
          )}
          {metrics.potOdds != null && (
            <span className={styles.metricPill}>
              {t('common:metricPotOdds')} {(metrics.potOdds * 100).toFixed(1)}%
            </span>
          )}
          {metrics.ev != null && (
            <span className={`${styles.metricPill} ${metrics.ev >= 0 ? styles.evPos : styles.evNeg}`}>
              EV {metrics.ev >= 0 ? '+' : ''}{Number(metrics.ev).toFixed(2)} BB
            </span>
          )}
          {metrics.simulations != null && (
            <span className={styles.metricPill}>
              {t('common:metricSims')} {metrics.simulations}
            </span>
          )}
        </div>
      )}

      {candidates.length > 0 && (
        <div className={styles.candidates}>
          {candidates.slice(0, compact ? 4 : 5).map((c, idx) => {
            const pct = Math.max(0, Math.min(100, Math.round((c.probability || 0) * 100)));
            const isChosen = c.actionType === decision.actionType
              && (c.amount || 0) === (decision.amount || 0);
            return (
              <div key={idx} className={`${styles.candRow} ${isChosen ? styles.candChosen : ''}`}>
                <span className={styles.candLabel}>
                  {c.actionType}{c.amount > 0 ? ` $${c.amount}` : ''}
                </span>
                <div className={styles.barTrack}>
                  <div className={styles.barFill} style={{ width: `${pct}%` }} />
                </div>
                <span className={styles.candPct}>{pct}%</span>
                {c.ev != null && (
                  <span className={styles.candEv}>
                    {c.ev >= 0 ? '+' : ''}{Number(c.ev).toFixed(1)}
                  </span>
                )}
              </div>
            );
          })}
        </div>
      )}

      {text && <div className={styles.summary}>{text}</div>}
    </div>
  );
}
