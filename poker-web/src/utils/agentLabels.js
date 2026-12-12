const AGENT_LABELS = {
  simple: 'Simple',
  monte_carlo: 'Monte Carlo',
  mcts: 'IS-MCTS',
  mccfr: 'MCCFR GTO',
  react: 'ReAct LLM',
};

export function getAgentLabel(agentType) {
  return AGENT_LABELS[agentType] || agentType || 'AI';
}
