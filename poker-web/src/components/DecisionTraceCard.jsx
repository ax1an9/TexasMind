import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getAgentLabel, KNOWN_INTENTS } from '../utils/agentLabels';
import styles from './DecisionTraceCard.module.css';

function buildFactorPills(details, decision, t) {
  if (!details || typeof details !== 'object') return [];
  const pills = [];

  if (details.position) {
    pills.push(`${t('common:detailPosition')}: ${details.position}`);
  }
  if (details.boardTexture && details.boardTexture !== 'PREFLOP') {
    pills.push(`${t('common:detailBoardTexture')}: ${details.boardTexture}`);
  }
  if (details.drawType && details.drawType !== 'NONE') {
    pills.push(`${t('common:detailDraw')}: ${details.drawType}`);
  }
  if (details.hasBlocker === true) {
    pills.push(t('common:detailBlocker'));
  }
  if (details.preflopTier) {
    pills.push(`${t('common:detailPreflopTier')}: ${details.preflopTier}`);
  }
  if (details.handRank) {
    pills.push(`${t('common:detailHandRank')}: ${details.handRank}`);
  }
  if (details.handBucket != null) {
    pills.push(`${t('common:detailHandBucket')}: ${details.handBucket}`);
  }
  if (details.activeOpponents != null) {
    pills.push(`${t('common:detailOpponents')}: ${details.activeOpponents}`);
  }
  if (details.determinizations != null) {
    pills.push(`${t('common:detailDeterminizations')}: ${details.determinizations}`);
  }
  if (details.maxDepth != null) {
    pills.push(`${t('common:detailMaxDepth')}: ${details.maxDepth}`);
  }
  if (details.blueprintHit) {
    pills.push(`${t('common:detailBlueprint')}: ${details.blueprintHit}`);
  }
  if (details.infosetVisits != null && Number(details.infosetVisits) > 0) {
    pills.push(`${t('common:detailVisits')}: ${details.infosetVisits}`);
  }
  if (
    details.executionPath
    && details.executionPath !== decision.agentType
    && details.executionPath !== 'fallback'
  ) {
    pills.push(`${t('common:detailPath')}: ${details.executionPath}`);
  }

  return pills;
}

export default function DecisionTraceCard({ decision, compact = false }) {
  const { t } = useTranslation(['common']);
  const [showFullReasoning, setShowFullReasoning] = useState(false);

  if (!decision) return null;

  const agentType = decision.agentType || decision.executionPath || 'ai';
  const metrics = decision.metrics;
  const candidates = decision.candidates || [];
  const details = decision.details || {};
  const intent = typeof details.intent === 'string' ? details.intent : null;
  const isFallback = decision.executionPath === 'fallback' || details.fallback === true;
  const hasConfidence = decision.confidence != null && Number(decision.confidence) > 0;
  const hasMetrics = Boolean(
    hasConfidence
    || (metrics && (
      metrics.equity != null
      || metrics.potOdds != null
      || metrics.ev != null
      || metrics.simulations != null
    ))
  );
  const factorPills = buildFactorPills(details, decision, t);
  const summaryText = decision.summary || decision.reasoning;
  const hasExtraReasoning = Boolean(
    decision.reasoning
    && decision.summary
    && decision.reasoning.trim() !== decision.summary.trim()
  );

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
        {intent && (
          <span className={`${styles.intentBadge} ${styles[`intent_${intent}`] || ''}`}>
            {KNOWN_INTENTS.has(intent) ? t(`common:intent_${intent}`) : intent}
          </span>
        )}
        {isFallback && (
          <span className={styles.fallbackBadge}>{t('common:badgeFallback')}</span>
        )}
        <span className={`${styles.badge} ${styles[`badge_${agentType}`] || ''}`}>
          {getAgentLabel(agentType)}
          {decision.latencyMs > 0 ? ` · ${decision.latencyMs}ms` : ''}
        </span>
      </div>

      {hasMetrics && (
        <div className={styles.metricsRow}>
          {metrics?.equity != null && (
            <span className={styles.metricPill}>
              {t('common:metricEquity')} {(metrics.equity * 100).toFixed(1)}%
            </span>
          )}
          {metrics?.potOdds != null && (
            <span className={styles.metricPill}>
              {t('common:metricPotOdds')} {(metrics.potOdds * 100).toFixed(1)}%
            </span>
          )}
          {metrics?.ev != null && (
            <span className={`${styles.metricPill} ${metrics.ev >= 0 ? styles.evPos : styles.evNeg}`}>
              EV {metrics.ev >= 0 ? '+' : ''}{Number(metrics.ev).toFixed(2)} BB
            </span>
          )}
          {metrics?.simulations != null && (
            <span className={styles.metricPill}>
              {t('common:metricSims')} {metrics.simulations}
            </span>
          )}
          {hasConfidence && (
            <span className={styles.metricPill}>
              {t('common:metricConfidence')} {(Number(decision.confidence) * 100).toFixed(0)}%
            </span>
          )}
        </div>
      )}

      {factorPills.length > 0 && (
        <div className={styles.factorsRow}>
          {factorPills.map((pill, idx) => (
            <span key={idx} className={styles.factorPill}>{pill}</span>
          ))}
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

      {summaryText && <div className={styles.summary}>{summaryText}</div>}

      {hasExtraReasoning && (
        <div className={styles.reasoningWrap}>
          <button
            type="button"
            className={styles.reasoningToggle}
            onClick={() => setShowFullReasoning((v) => !v)}
          >
            {showFullReasoning ? t('common:replayCollapseReasoning') : t('common:replayExpandReasoning')}
          </button>
          {showFullReasoning && (
            <pre className={styles.reasoningBox}>{decision.reasoning}</pre>
          )}
        </div>
      )}
    </div>
  );
}
