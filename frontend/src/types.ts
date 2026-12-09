export type Role = "ADMIN" | "PROMPT_CREATOR" | "PROMPT_WRITER" | "CONSUMER" | "ANALYST";

export interface Me {
  id: number;
  username: string;
  displayName: string;
  roles: Role[];
  executionMode: "DEMO" | "LIVE";
}

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

export interface Pricing {
  id: number;
  version: number;
  inputPricePerMtok: number;
  outputPricePerMtok: number;
  cachedInputPricePerMtok: number | null;
  longContextThresholdTokens: number | null;
  longInputPricePerMtok: number | null;
  longOutputPricePerMtok: number | null;
  currency: string;
  sourceUrl: string | null;
  verifiedOn: string | null;
  notes: string | null;
  active: boolean;
  createdAt: string;
  priceSource: "ADMIN" | "CATALOG" | "COMMUNITY";
}

export interface LiteLlmPricingSnapshot {
  inputPricePerMtok: number | null;
  outputPricePerMtok: number | null;
  cachedInputPricePerMtok: number | null;
  contextWindowTokens: number | null;
  maxOutputTokens: number | null;
  longContextThresholdTokens: number | null;
  longInputPricePerMtok: number | null;
  longOutputPricePerMtok: number | null;
  priceSource: string | null;
  verifiedOn: string | null;
  version: number | null;
}

export interface LiteLlmPreviewItem {
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  displayName: string;
  action: "CREATE" | "UPDATE" | "PROTECTED_ADMIN" | "UNCHANGED" | "UNMATCHED";
  adminEntered: boolean;
  limitsDiffer: boolean;
  matchedKey: string | null;
  matchedProvider: string | null;
  current: LiteLlmPricingSnapshot;
  imported: LiteLlmPricingSnapshot | null;
}

export interface LiteLlmPreviewResult {
  sourceMode: "REMOTE" | "BUNDLED" | "BUNDLED_FALLBACK";
  sourceUrl: string;
  warning: string | null;
  verifiedOn: string;
  catalogSize: number;
  items: LiteLlmPreviewItem[];
}

export interface LiteLlmImportResult {
  sourceMode: "REMOTE" | "BUNDLED" | "BUNDLED_FALLBACK";
  verifiedOn: string;
  updatedCount: number;
  skippedAdminCount: number;
  unchangedCount: number;
  unmatchedCount: number;
  items: LiteLlmPreviewItem[];
}

export interface ModelHealthItem {
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  displayName: string;
  ok: boolean;
  latencyMs: number | null;
  errorType: string | null;
  errorMessage: string | null;
  disabled: boolean;
}

export interface ModelHealthReport {
  executionMode: "DEMO" | "LIVE";
  totalChecked: number;
  healthyCount: number;
  failingCount: number;
  disabledCount: number;
  results: ModelHealthItem[];
}

export interface Model {
  id: number;
  providerCode: string;
  modelIdentifier: string;
  displayName: string;
  supportsNativeJsonSchema: boolean;
  supportsJsonMode: boolean;
  supportsEffort: boolean;
  contextWindowTokens: number;
  maxOutputTokens: number;
  /** switched on by an admin */
  enabled: boolean;
  /** offered by the current API key (false when the key is missing or no longer lists it) */
  available: boolean;
  /** enabled && available: can be picked for a run */
  usable: boolean;
  /** DISCOVERED (listed by the key), CONFIGURED (pinned in OPENAI_MODELS / ANTHROPIC_MODELS) or MANUAL (added by an admin) */
  source: "DISCOVERED" | "CONFIGURED" | "MANUAL";
  lastSyncedAt: string | null;
  notes: string | null;
  activePricing: Pricing | null;
}

export interface ProviderSync {
  provider: string;
  keyConfigured: boolean;
  status: "OK" | "WARNING" | "ERROR" | "NO_KEY";
  message: string;
  pinned: string[];
  found: number;
  added: number;
  updated: number;
  markedUnavailable: number;
  priced: number;
  models: string[];
}

export interface SyncResult {
  startedAt: string;
  finishedAt: string;
  providers: ProviderSync[];
}

export type PromptVariableType = "TEXT" | "LONG_TEXT" | "NUMBER" | "SELECT" | "DATE" | "BOOLEAN";

export interface PromptVariable {
  name: string;
  description?: string | null;
  helpText?: string | null;
  required: boolean;
  defaultValue?: string | null;
  label?: string | null;
  type?: PromptVariableType | null;
  options?: string[] | null;
  factKey?: string | null;
}

export interface PromptVersion {
  id: number;
  versionNumber: number;
  systemInstructions: string;
  userTemplate: string;
  variables: PromptVariable[];
  outputFormat: "TEXT" | "JSON";
  outputSchema: any;
  changeNote: string | null;
  createdAt: string;
}

export interface Prompt {
  id: number;
  name: string;
  description: string | null;
  category?: string | null;
  status: "DRAFT" | "APPROVED" | "ARCHIVED";
  ownerId: number;
  ownerName: string;
  currentVersion: PromptVersion | null;
  canEdit: boolean;
  canExecute: boolean;
  memoryTypes?: MemoryType[];
  memoryWrite?: boolean;
  icon?: string | null;
  updatedAt: string;
}

export interface ConsumerPrompt {
  id: number;
  name: string;
  description: string | null;
  category: string | null;
  status: "DRAFT" | "APPROVED" | "ARCHIVED";
  versionNumber: number;
  variables: PromptVariable[];
  outputFormat: "TEXT" | "JSON";
  outputSchema: any;
  canExecute: boolean;
  memoryTypes?: MemoryType[];
  memoryWrite?: boolean;
  icon?: string | null;
  personal?: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface PersonalAssistant {
  id: number;
  name: string;
  description: string | null;
  systemInstructions: string;
  memoryTypes: MemoryType[];
  memoryWrite: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Run {
  id: number;
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  modelDisplayName: string;
  attempt: number;
  retryOfRunId: number | null;
  superseded: boolean;
  status: "PENDING" | "RUNNING" | "SUCCEEDED" | "FAILED" | "TIMEOUT";
  demo: boolean;
  responseText: string | null;
  errorType: string | null;
  errorMessage: string | null;
  latencyMs: number | null;
  structuredOutputMode: string | null;
  jsonParseStatus: string;
  jsonParseError: string | null;
  jsonExtractedFromCodeFence: boolean;
  schemaValidationStatus: string;
  schemaErrors: string[] | null;
  providerMetadata: Record<string, unknown> | null;
  usage: { inputTokens: number; outputTokens: number; totalTokens: number; cachedInputTokens: number; reasoningTokens: number; source: string } | null;
  cost: { totalCost: number; inputCost: number; outputCost: number; currency: string; basis: string; pricingVersion: number; longContextApplied: boolean } | null;
  ttftMs?: number | null;
  streaming?: boolean;
  startedAt?: string | null;
  completedAt?: string | null;
  confidence?: number | null;
  myVote?: 1 | -1 | null;
  myComment?: string | null;
}

export type ResponseDetail = "LOW" | "MEDIUM" | "HIGH";

export interface Experiment {
  id: number;
  title: string;
  userId: number;
  userName: string;
  promptId: number | null;
  promptName: string | null;
  promptVersionNumber: number | null;
  systemSnapshot?: string | null;
  templateSnapshot?: string | null;
  resolvedPrompt?: string | null;
  variableValues: Record<string, string>;
  outputFormat: "TEXT" | "JSON";
  outputSchema: any;
  executionMode: "DEMO" | "LIVE";
  responseDetail?: ResponseDetail;
  createdAt: string;
  runs: Run[];
  complete: boolean;
}

export type Scope = "USER" | "PROJECT" | "WORKSPACE" | "THREAD";
export type Category = "PREFERENCE" | "PROJECT_FACT" | "DECISION" | "CONSTRAINT" | "OPEN_TASK" | "REFERENCE" | "NOTE";
export const SCOPES: Scope[] = ["USER", "PROJECT", "WORKSPACE", "THREAD"];
export const CATEGORIES: Category[] = ["PREFERENCE", "PROJECT_FACT", "DECISION", "CONSTRAINT", "OPEN_TASK", "REFERENCE", "NOTE"];

export interface Memory {
  id: number;
  scope: Scope;
  category: Category;
  content: string;
  pinned: boolean;
  active: boolean;
  source: string;
  projectId: number | null;
  projectName: string | null;
  threadId: number | null;
  ownerName: string;
  canEdit: boolean;
  updatedAt: string;
}

export interface Thread {
  id: number;
  title: string;
  summary: string;
  projectId: number | null;
  projectName: string | null;
  messageCount: number;
  lastModel: string | null;
  updatedAt: string;
}

export interface ContextSummary {
  historyMessages: number;
  relevantMessages: number;
  memories: number;
  threadSummaryUsed: boolean;
  olderMessagesRetrieved: boolean;
  approxChars: number;
  approxTokens: number;
  charBudget: number;
  trimmed: boolean;
  duplicatesRemoved: number;
  notes: string[];
}

export interface Message {
  id: number;
  threadId: number;
  role: "USER" | "ASSISTANT";
  content: string;
  status: "COMPLETE" | "FAILED";
  errorMessage: string | null;
  modelId: number | null;
  providerCode: string | null;
  modelIdentifier: string | null;
  demo: boolean;
  source: "APP" | "MCP";
  externalClient: string | null;
  latencyMs: number | null;
  contextSummary: ContextSummary | null;
  createdAt: string;
  usage?: { inputTokens: number; outputTokens: number; totalTokens: number; source: string; totalCost: number | null; costBasis: string | null } | null;
}

export interface Project {
  id: number;
  name: string;
  description: string | null;
  memberIds: number[];
}

// ---------------------------------------------------------------- LLM evals

export type CheckType = "json_valid" | "schema_valid" | "field_equals" | "field_in_range" | "contains" | "not_contains"
  | "regex" | "max_latency_ms" | "max_cost_usd" | "llm_judge";

export interface EvalCheck {
  type: CheckType;
  path?: string;
  value?: unknown;
  min?: number;
  max?: number;
  pattern?: string;
  caseSensitive?: boolean;
  criteria?: string;
  minScore?: number;
}

export interface CheckResult {
  type: string;
  label: string;
  status: "PASS" | "FAIL" | "SKIPPED" | "ERROR";
  detail: string;
}

export interface EvalSuite {
  id: number;
  promptId: number;
  promptName: string;
  promptStatus: string;
  name: string;
  description: string | null;
  createdBy: number;
  createdByName: string;
  caseCount: number;
  runCount: number;
  lastRun: { id: number; status: string; executionMode: string; passRate: number | null; createdAt: string } | null;
  createdAt: string;
  updatedAt: string;
}

export interface EvalCase {
  id: number;
  suiteId: number;
  name: string;
  variableValues: Record<string, string>;
  expectedOutput: string | null;
  checks: EvalCheck[];
  position: number;
}

export interface EvalRunSummary {
  id: number;
  suiteId: number;
  status: "RUNNING" | "COMPLETED" | "FAILED";
  executionMode: "DEMO" | "LIVE";
  promptVersionNumber: number;
  userId: number;
  userName: string;
  modelIds: number[];
  judgeModelId: number | null;
  judgeModelName: string | null;
  judgePromptVersion: string | null;
  selfJudged: boolean;
  caseCount: number;
  resultsDone: number;
  resultsExpected: number;
  passRate: number | null;
  errorMessage: string | null;
  createdAt: string;
  completedAt: string | null;
}

export interface EvalSuiteDetail {
  suite: EvalSuite;
  promptVersionNumber: number;
  variables: PromptVariable[];
  outputFormat: "TEXT" | "JSON";
  hasSchema: boolean;
  canManage: boolean;
  canRun: boolean;
  cases: EvalCase[];
  runs: EvalRunSummary[];
}

export interface ModelScore {
  rank: number;
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  displayName: string;
  cases: number;
  passed: number;
  passRate: number | null;
  avgScore: number | null;
  avgJudgeScore: number | null;
  avgLatencyMs: number | null;
  totalTokens: number;
  totalCost: number;
  failedCalls: number;
  selfJudged: boolean;
}

export interface EvalCell {
  modelId: number;
  passed: boolean;
  score: number;
  checks: CheckResult[];
  judgeScore: number | null;
  judgeReason: string | null;
  runId: number | null;
  runStatus: string | null;
  output: string | null;
  latencyMs: number | null;
  cost: number | null;
  experimentId: number | null;
}

export interface EvalRunDetail {
  run: EvalRunSummary;
  suiteId: number;
  suiteName: string;
  promptId: number;
  promptName: string;
  leaderboard: ModelScore[];
  cases: { caseId: number; name: string; variableValues: Record<string, string>; expectedOutput: string | null; checks?: EvalCheck[]; results: EvalCell[] }[];
  judgeUsage: { calls: number; totalTokens: number; totalCost: number };
}

// ---- Compare chat (several models answer the same questions; graded without a golden set)
export interface CompareUsage {
  calls: number;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  totalCost: number | null;
  source: "PROVIDER" | "ESTIMATED" | "DEMO";
  costBasis: string | null;
}

export interface CompareSession {
  id: number;
  ownerId: number;
  ownerName: string;
  title: string;
  systemPrompt: string;
  modelIds: number[];
  judgeModelId: number | null;
  promptId?: number | null;
  promptName?: string | null;
  promptVersionId?: number | null;
  selfJudged: boolean;
  archived: boolean;
  turnCount: number;
  goldenCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface CompareReply {
  id: number;
  turnId: number;
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  modelDisplayName: string;
  status: "RUNNING" | "COMPLETE" | "FAILED";
  content: string;
  originalContent: string | null;
  edited: boolean;
  editedAt: string | null;
  errorMessage: string | null;
  latencyMs: number | null;
  ttftMs: number | null;
  attempt: number;
  demo: boolean;
  judgeScore: number | null;
  judgeReason: string | null;
  userRating: 1 | -1 | null;
  userComment?: string | null;
  usage: CompareUsage | null;
  streaming?: boolean;
}

export interface CompareTurn {
  id: number;
  sessionId: number;
  question: string;
  isManual: boolean;
  bestModelId: number | null;
  goldenSource: "NONE" | "MODEL" | "EDITED" | "MANUAL";
  goldenAnswer: string | null;
  goldenUpdatedAt: string | null;
  judgeStatus: "NONE" | "DONE" | "FAILED";
  judgeModelId: number | null;
  judgePromptVersion: string | null;
  selfJudged: boolean;
  judgeBestModelId: number | null;
  judgeSummary: string | null;
  judgeError: string | null;
  judgeUsage: CompareUsage | null;
  createdAt: string;
  replies: CompareReply[];
}

export interface CompareSessionDetail {
  session: CompareSession;
  models: Model[];
  judgeModel: Model | null;
  turns: CompareTurn[];
}

export interface CompareModelStats {
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  displayName: string;
  answers: number;
  failed: number;
  avgLatencyMs: number | null;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  cost: number;
  avgJudgeScore: number | null;
  judged: number;
  judgeWins: number;
  userBestPicks: number;
  thumbsUp: number;
  thumbsDown: number;
  avgAnswerChars: number | null;
  selfJudged: boolean;
}

export interface CompareStats {
  sessions: number;
  turns: number;
  judgedTurns: number;
  goldenTurns: number;
  agreementTurns: number;
  /** share of turns (with both a user pick and a judge verdict) where the judge picked the same answer as the user */
  judgeUserAgreement: number | null;
  judgeCalls: number;
  judgeTokens: number;
  judgeCost: number;
  selfJudged: boolean;
  models: CompareModelStats[];
}

export interface GoldenItem {
  turnId: number;
  sessionId: number;
  sessionTitle: string;
  earlierQuestions: string[];
  question: string;
  bestModelId: number | null;
  bestModelName: string;
  goldenSource: "MODEL" | "EDITED" | "MANUAL";
  edited: boolean;
  originalContent: string | null;
  referenceAnswer: string;
  judgeScore: number | null;
  createdAt: string | null;
}

export interface FeedbackItem {
  id: number;
  sessionId: number;
  sessionTitle: string;
  turnId: number;
  replyId: number;
  experimentId?: number | null;
  executionRunId?: number | null;
  userId: number;
  userName: string;
  vote: 1 | -1;
  comment: string | null;
  question: string;
  answerSnippet: string;
  addressed: boolean;
  addressedByPromptId: number | null;
  addressedByPromptName: string | null;
  addressedByPromptVersionId: number | null;
  addressedByVersionNumber: number | null;
  addressedAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface FeedbackGroup {
  groupKey: string;
  promptKey: string;
  promptId: number | null;
  promptName: string | null;
  promptStatus: string | null;
  systemPrompt: string;
  modelId: number;
  providerCode: string;
  modelIdentifier: string;
  modelDisplayName: string;
  thumbsDownCount: number;
  thumbsUpCount: number;
  commentCount: number;
  unaddressedCount: number;
  latestAt: string;
  items: FeedbackItem[];
}

export interface ImprovementsPromptOption {
  key: string;
  promptId: number | null;
  label: string;
  systemPrompt: string;
}

export interface ImprovementsModelOption {
  modelId: number;
  displayName: string;
  providerCode: string;
  modelIdentifier: string;
}

export interface ImprovementsResponse {
  groups: FeedbackGroup[];
  promptOptions: ImprovementsPromptOption[];
  modelOptions: ImprovementsModelOption[];
}

export interface SuggestFixResponse {
  currentSystemInstructions: string;
  suggestedSystemInstructions: string;
  currentUserTemplate: string;
  suggestedUserTemplate: string;
  rationale: string;
  modelId: number;
  modelDisplayName: string;
  demo: boolean;
  inputTokens: number;
  outputTokens: number;
}

export type BudgetState = "OK" | "WARNING" | "EXCEEDED";

export interface BudgetWarning {
  budgetId: number;
  scope: "USER" | "MODEL";
  label: string;
  monthlyLimitUsd: number;
  spentUsd: number;
  projectedUsd: number;
  state: BudgetState;
  projectedState: BudgetState;
  message: string;
}

export interface CostEstimate {
  demo: boolean;
  inputTokens: number;
  basis?: string;
  responseDetail?: ResponseDetail;
  models: {
    modelId: number;
    displayName: string;
    providerCode: string;
    inputTokens: number;
    basis?: string;
    expectedOutputTokens: number;
    outputBasis: "HISTORY" | "DEFAULT";
    maxOutputTokens: number;
    priced: boolean;
    expectedCost: number | null;
    maxCost: number | null;
    contextWindowError: string | null;
  }[];
  expectedTotal: number;
  maxTotal: number;
  allPriced: boolean;
  budgetWarnings: BudgetWarning[];
  note: string;
}

export interface Budget {
  id: number;
  scope: "USER" | "MODEL";
  userId: number | null;
  userName: string | null;
  modelId: number | null;
  modelName: string | null;
  monthlyLimitUsd: number;
  warnPercent: number;
  spentUsd: number;
  percentUsed: number;
  state: BudgetState;
  createdAt: string;
}

export interface BudgetOverview {
  month: string;
  monthStart: string;
  resetsOn: string;
  countsDemoSpend: boolean;
  budgets: Budget[];
}

export interface AskSpend {
  month: string;
  monthStart: string;
  resetsOn: string;
  countsDemoSpend: boolean;
  executions: number;
  inputTokens: number;
  outputTokens: number;
  totalTokens: number;
  spentUsd: number;
  budgetLimitUsd: number | null;
  warnPercent: number | null;
  remainingUsd: number | null;
  percentUsed: number | null;
  percentLeft: number | null;
  state: BudgetState | null;
}

export type FinanceGroup = "INCOME" | "DEDUCTION" | "TAX" | "LOAN" | "OTHER";
export type FinancePeriod = "MONTHLY" | "ANNUAL" | "NONE";

export interface FinanceField {
  key: string;
  label: string;
  group: FinanceGroup;
  defaultPeriod: FinancePeriod;
  synonyms: string[];
}

export interface FactValue {
  amount: number | null;
  currency: string | null;
  period: FinancePeriod;
  text: string | null;
}

export interface FactHistoryEntry {
  id: number;
  value: FactValue;
  source: "FORM" | "CHAT" | "MANUAL";
  createdAt: string;
  status: "ACTIVE" | "SUPERSEDED" | "DELETED";
}

export interface FinanceFact {
  id: number;
  userId: number;
  fieldKey: string;
  label: string;
  group: FinanceGroup;
  value: FactValue;
  source: "FORM" | "CHAT" | "MANUAL";
  sourceMessageId: number | null;
  quote: string | null;
  confidence: number;
  clarity?: "CLEAR" | "VAGUE";
  status: "ACTIVE" | "SUPERSEDED" | "DELETED";
  supersedesId: number | null;
  createdAt: string;
  history: FactHistoryEntry[];
}

export interface FinanceConsent {
  rememberFacts: boolean;
  updatedAt: string | null;
}

export interface Citation {
  refId: string;
  kind: "FACT" | "CALCULATED";
  label: string;
  detail: string;
  factId: number | null;
  fieldKey: string | null;
}

export type MemoryType =
  | "PROFILE"
  | "PREFERENCE"
  | "WORK"
  | "EDUCATION"
  | "PERSONAL"
  | "GOAL"
  | "HEALTH"
  | "FINANCE"
  | "OTHER";

export interface MemoryKey {
  key: string;
  memoryType: MemoryType;
  label: string;
  defaultPeriod: FinancePeriod;
  synonyms: string[];
  sensitive: boolean;
}

export interface MemoryValue {
  amount: number | null;
  currency: string | null;
  period: FinancePeriod;
  text: string | null;
}

export interface MemoryHistoryEntry {
  id: number;
  value: MemoryValue;
  text: string;
  source: "FORM" | "CHAT" | "MANUAL" | "MIGRATED";
  createdAt: string;
  status: "ACTIVE" | "SUPERSEDED" | "DELETED";
}

export interface MemoryItem {
  id: number;
  userId: number;
  type: MemoryType;
  key: string;
  label: string;
  text: string;
  value: MemoryValue;
  clarity: "CLEAR" | "VAGUE";
  sensitive: boolean;
  source: "FORM" | "CHAT" | "MANUAL" | "MIGRATED";
  sourceConversationId: number | null;
  sourceMessageId: number | null;
  sourceAssistantName: string | null;
  quote: string | null;
  confidence: number;
  status: "ACTIVE" | "SUPERSEDED" | "DELETED";
  supersedesId: number | null;
  createdAt: string;
  updatedAt: string;
  history: MemoryHistoryEntry[];
}

export interface MemorySettings {
  memoryEnabled: boolean;
}

export interface AdminMemoryStats {
  usersWithMemoryOn: number;
  memoriesByType: Record<string, number>;
  vagueCount: number;
  skippedOtherCount: number;
  skippedHypotheticalCount: number;
}

export interface MemoryEvent {
  type: "SAVED" | "SUGGESTED" | "VAGUE" | "SAFETY_SKIP" | "UNDONE" | "DISMISSED" | "FORGOT";
  memoryId: number | null;
  previousMemoryId: number | null;
  factId: number | null;
  previousFactId: number | null;
  memoryType: string | null;
  key: string | null;
  fieldKey: string | null;
  label: string;
  summary: string;
  confidence: number | null;
  rawValue: string | null;
  period: string | null;
  clarity?: "CLEAR" | "VAGUE";
  sensitive?: boolean;
}

export interface VerificationReport {
  allVerified: boolean;
  unverifiedNumbers: string[];
}

export interface AskMessage {
  id: number;
  conversationId: number;
  role: "USER" | "ASSISTANT";
  modelId: number | null;
  modelDisplayName: string | null;
  providerCode: string | null;
  modelIdentifier: string | null;
  content: string;
  responseDetail: string;
  outputFormat: "TEXT" | "JSON";
  status: "PENDING" | "RUNNING" | "SUCCEEDED" | "FAILED" | "TIMEOUT";
  errorMessage: string | null;
  structuredOutputMode: string | null;
  jsonParseStatus: string | null;
  schemaValidationStatus: string | null;
  schemaErrors: string[];
  clarifyKey: string | null;
  citations: Citation[];
  verification: VerificationReport | null;
  memoryEvents: MemoryEvent[];
  inputTokens: number | null;
  outputTokens: number | null;
  cost: number | null;
  latencyMs: number | null;
  ttftMs: number | null;
  rating: boolean | null;
  demo: boolean;
  rawJson: any;
  createdAt: string;
}

export interface AskConversation {
  id: number;
  userId: number;
  promptId: number | null;
  promptName: string | null;
  promptCategory: string | null;
  promptIcon: string | null;
  modelId: number | null;
  modelDisplayName: string | null;
  title: string;
  temporary: boolean;
  pinned?: boolean;
  totalInputTokens: number;
  totalOutputTokens: number;
  totalCost: number;
  createdAt: string;
  updatedAt: string;
  messages: AskMessage[];
}

export interface AskModelEstimate {
  modelId: number;
  displayName: string;
  providerCode: string;
  inputTokens: number;
  basis: string;
  expectedOutputTokens: number;
  outputBasis: string;
  maxOutputTokens: number;
  priced: boolean;
  expectedCost: number | null;
  maxCost: number | null;
  contextWindowError: string | null;
}

export interface AskEstimate {
  demo: boolean;
  inputTokens: number;
  basis: string;
  responseDetail: ResponseDetail;
  models: AskModelEstimate[];
  expectedTotal: number;
  maxTotal: number;
  allPriced: boolean;
  budgetWarnings: any[];
  note: string;
}
