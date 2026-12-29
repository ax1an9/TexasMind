const AGENT_LABELS = {
  simple: 'Simple',
  monte_carlo: 'Monte Carlo',
  mcts: 'IS-MCTS',
  mccfr: 'MCCFR GTO',
  react: 'ReAct LLM',
};

export const KNOWN_INTENTS = new Set([
  'VALUE',
  'SEMI_BLUFF',
  'BLUFF',
  'POT_CONTROL',
  'DEFEND',
  'FOLD',
]);

export function getAgentLabel(agentType) {
  return AGENT_LABELS[agentType] || agentType || 'AI';
}
