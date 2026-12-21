// Understudy dashboard: a dependency-free ES module talking to Understudy's REST API on the same origin.
// Every value from the API is inserted as text (never as HTML). Sign-in happens before the page loads (the browser's
// HTTP Basic prompt or the OpenID Connect provider); the server checks every request, the page only hides what the
// signed-in role may not do.

const REFRESH_INTERVAL_MS = 5000;

const STAGE_LABELS = {
  NOT_CONFIGURED: 'Not configured',
  COLLECTING: 'Collecting',
  SHADOW: 'Shadow',
  READY: 'Ready',
  GRADUATED: 'Graduated',
  PAUSED: 'Paused',
  DEMOTED: 'Demoted',
};

const ROLE_LABELS = { OPERATOR: 'Operator', VIEWER: 'Viewer' };

const state = {
  me: null,
  tasks: [],
  selected: selectionFromHash(),
  detail: null,
  detailMissing: false,
  busy: false,
  errorSource: null,
  rendered: { tasks: null, detail: null },
};

let refreshTimer;

// ---- API --------------------------------------------------------------------------------------

/** An RFC 9457 problem detail returned by the API, or a stand-in when the response had none. */
class ApiError extends Error {
  constructor(status, problem) {
    super(problem.detail || problem.title || `Request failed with status ${status}`);
    this.status = status;
    this.title = problem.title || (status === 401 ? 'Sign-in required' : `Request failed (${status})`);
    this.detail = problem.detail || (status === 401 ? 'Reload the page and sign in to use Understudy.' : '');
    this.reasons = Array.isArray(problem.reasons) ? problem.reasons : [];
  }
}

async function api(path, { method = 'GET', body } = {}) {
  const headers = { Accept: 'application/json, application/problem+json' };
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  const csrf = csrfToken();
  if (method !== 'GET' && csrf) {
    headers['X-XSRF-TOKEN'] = csrf;
  }
  let response;
  try {
    response = await fetch(path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      cache: 'no-store',
    });
  } catch {
    throw new ApiError(0, { title: 'Understudy is not reachable', detail: 'Check that the service is running.' });
  }
  if (!response.ok) {
    throw new ApiError(response.status, await problemOf(response));
  }
  return response;
}

/** Sign-in mode "oidc" keeps a session, protected by a CSRF token Understudy sets as a cookie; changes echo it. */
function csrfToken() {
  const cookie = document.cookie.split('; ').find((entry) => entry.startsWith('XSRF-TOKEN='));
  return cookie ? decodeURIComponent(cookie.slice('XSRF-TOKEN='.length)) : null;
}

async function problemOf(response) {
  const type = response.headers.get('Content-Type') || '';
  if (!type.includes('json')) {
    return {};
  }
  try {
    return await response.json();
  } catch {
    return {};
  }
}

const getJson = async (path) => (await api(path)).json();
const DEFAULT_TENANT = '<default>';
const tenantOf = (task) => (task.tenantId === DEFAULT_TENANT ? '' : task.tenantId);
const taskId = (task) => [task.processId, task.elementId, tenantOf(task)].filter(Boolean).join(':');
const taskPath = (id, suffix = '') => `/api/tasks/${encodeURIComponent(id)}${suffix}`;

// ---- refresh ----------------------------------------------------------------------------------

async function refresh() {
  try {
    if (!state.me) {
      state.me = await getJson('/api/me');
      renderAccount();
    }
    if (state.me.roles.length === 0) {
      throw new ApiError(403, {
        title: 'No Understudy role',
        detail: `${state.me.name} is signed in but has no Understudy role. Ask an administrator for the viewer or operator role.`,
      });
    }
    const tasks = await getJson('/api/tasks');
    const selected = state.selected;
    let detail = null;
    let missing = false;
    if (selected) {
      try {
        detail = await getJson(taskPath(selected));
      } catch (error) {
        if (error.status !== 404) {
          throw error;
        }
        missing = true;
      }
    }
    if (selected !== state.selected) {
      return; // the user picked another task meanwhile; its own refresh is under way
    }
    state.tasks = tasks;
    state.detail = detail;
    state.detailMissing = missing;
    renderIfChanged();
    document.getElementById('refresh-state').textContent = `Updated ${new Date().toLocaleTimeString()}`;
    if (state.errorSource === 'refresh') {
      clearError();
    }
  } catch (error) {
    document.getElementById('refresh-state').textContent = 'Refresh failed';
    showError(error, 'refresh');
  }
}

/** Auto-refresh pauses while the tab is hidden, an action runs or a dialog is open. */
function scheduleRefresh() {
  clearTimeout(refreshTimer);
  refreshTimer = setTimeout(async () => {
    if (!document.hidden && !state.busy && !document.getElementById('confirm').open) {
      await refresh();
    }
    scheduleRefresh();
  }, REFRESH_INTERVAL_MS);
}

// ---- rendering --------------------------------------------------------------------------------

/** Re-renders only what changed, so a refresh does not disturb reading or keyboard focus. */
function renderIfChanged() {
  const tasksKey = JSON.stringify([state.tasks, state.selected]);
  if (tasksKey !== state.rendered.tasks) {
    state.rendered.tasks = tasksKey;
    keepingFocus(renderTasks);
  }
  const detailKey = JSON.stringify([state.selected, state.detail, state.detailMissing]);
  if (detailKey !== state.rendered.detail) {
    state.rendered.detail = detailKey;
    keepingFocus(renderDetail);
  }
}

function keepingFocus(render) {
  const key = document.activeElement?.dataset?.key;
  render();
  if (key) {
    document.querySelector(`[data-key="${CSS.escape(key)}"]`)?.focus();
  }
}

/** Creates an element. Children are nodes or text; strings never become markup. */
function h(tag, props, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(props ?? {})) {
    if (value === null || value === undefined || value === false) {
      continue;
    }
    if (name === 'class') {
      element.className = value;
    } else if (name.startsWith('on')) {
      element.addEventListener(name.slice(2), value);
    } else {
      element.setAttribute(name, value === true ? '' : String(value));
    }
  }
  element.append(...children.flat(Infinity)
    .filter((child) => child !== null && child !== undefined && child !== false)
    .map((child) => (child instanceof Node ? child : String(child))));
  return element;
}

const isOperator = () => state.me?.roles.includes('OPERATOR') ?? false;

function renderAccount() {
  const role = isOperator() ? 'OPERATOR' : state.me.roles[0];
  document.getElementById('account').textContent =
    `Signed in as ${state.me.name}${role ? ` · ${ROLE_LABELS[role] ?? role}` : ''}`;
  document.getElementById('sign-out').hidden = !csrfToken(); // mode "basic" has no session to end
}

async function signOut() {
  try {
    const response = await api('/logout', { method: 'POST' });
    window.location.assign(response.headers.get('Location') ?? '/');
  } catch (error) {
    showError(error);
  }
}

function renderTasks() {
  const list = document.getElementById('tasks');
  if (state.tasks.length === 0) {
    list.replaceChildren(h('li', { class: 'empty' },
      'No user tasks observed yet. Register Understudy\'s global user task listener and complete some tasks.'));
    return;
  }
  list.replaceChildren(...state.tasks.map(taskCard));
}

function taskCard(scorecard) {
  const id = taskId(scorecard.task);
  const live = scorecard.live;
  const selected = id === state.selected;
  return h('li', { class: selected ? 'task selected' : 'task', onclick: () => select(id) },
    h('div', { class: 'task-title' },
      h('h3', { class: 'task-name' },
        h('button', {
          type: 'button',
          class: 'task-link',
          'data-key': `task:${id}`,
          'aria-current': selected ? 'true' : null,
          'aria-describedby': `step-${id}`,
        }, scorecard.task.elementId)),
      stageBadge(scorecard.stage)),
    h('span', { class: 'task-process' }, scorecard.task.processId + (tenantOf(scorecard.task) && ` · tenant ${tenantOf(scorecard.task)}`)),
    h('dl', { class: 'task-metrics' },
      metric('Decided', count(scorecard.volume.decided)),
      metric('Median time', duration(scorecard.volume.medianHandlingSeconds)),
      metric('Confident agreement', live ? percent(live.confidentAgreement) : '—'),
      metric('Confident cases', live ? percent(live.coverage) : '—')),
    h('p', { class: 'next-step', id: `step-${id}` }, scorecard.nextStep));
}

function metric(label, value) {
  return h('div', null, h('dt', null, label), h('dd', null, value));
}

function stageBadge(stage) {
  return h('span', { class: `badge badge-${stage.toLowerCase()}` }, STAGE_LABELS[stage] ?? stage);
}

function renderDetail() {
  const body = document.getElementById('detail-body');
  if (!state.selected) {
    body.replaceChildren(h('p', { class: 'empty' }, 'Select a user task to see its evidence, rules and actions.'));
  } else if (state.detailMissing) {
    body.replaceChildren(h('p', { class: 'empty' }, `Understudy does not know user task ${state.selected}.`));
  } else if (!state.detail) {
    body.replaceChildren(h('p', { class: 'empty' }, 'Loading…'));
  } else {
    const detail = state.detail;
    // Sections that do not apply yet are null; replaceChildren would print them as text.
    body.replaceChildren(...[
      detailHeader(detail.scorecard),
      actionBar(detail),
      evidenceSection(detail),
      readinessSection(detail.scorecard),
      challengerSection(detail.scorecard),
      rulesSection(detail),
      disagreementsSection(detail),
      policySection(detail),
    ].filter(Boolean));
  }
}

function detailHeader(scorecard) {
  return h('div', { class: 'detail-header' },
    h('div', null,
      h('p', { class: 'detail-title' }, scorecard.task.elementId),
      h('p', { class: 'task-process' }, `Process ${scorecard.task.processId}${tenantOf(scorecard.task) && `, tenant ${tenantOf(scorecard.task)}`}`),
      h('p', { class: 'next-step' }, scorecard.nextStep)),
    stageBadge(scorecard.stage));
}

function section(title, ...content) {
  return h('section', null, h('h3', null, title), ...content);
}

function table(caption, headers, rows) {
  return h('div', { class: 'table-wrap' },
    h('table', null,
      caption ? h('caption', null, caption) : null,
      h('thead', null, h('tr', null, headers.map((header) => h('th', { scope: 'col' }, header)))),
      h('tbody', null, rows)));
}

function evidenceSection(detail) {
  const { scorecard, thresholds } = detail;
  const { live, recent, routing, volume } = scorecard;
  const rows = [
    evidenceRow('Decisions recorded', count(volume.decided),
      `at least ${detail.minTrainingDecisions} to train`, volume.decided >= detail.minTrainingDecisions),
  ];
  if (live) {
    rows.push(
      evidenceRow('Confident shadow decisions', count(live.confident),
        `at least ${thresholds.minShadowDecisions}`, live.confident >= thresholds.minShadowDecisions),
      evidenceRow('Agreement on confident decisions', percent(live.confidentAgreement),
        `at least ${percent(thresholds.agreementThreshold)}`,
        live.confident > 0 && live.confidentAgreement >= thresholds.agreementThreshold),
      evidenceRow('Proven agreement (95% certainty)', percent(live.provenAgreement),
        `at least ${percent(thresholds.provenAgreement)}`, live.provenAgreement >= thresholds.provenAgreement),
      evidenceRow('Different people behind those decisions', count(detail.deciders), '', null),
      evidenceRow('Agreement on all predictions', percent(live.agreement), '', null),
      evidenceRow('Expected automation rate', percent(expectedAutomation(detail)), 'only rules proven one by one', null),
      evidenceRow('Declined (missing or unexpected inputs)', `${count(live.abstained)} of ${count(live.scored)}`, '', null));
  }
  if (recent) {
    const judged = recent.confident >= thresholds.driftWindow;
    rows.push(evidenceRow(`Audited agreement (last ${count(recent.confident)} samples)`, percent(recent.confidentAgreement),
      `at least ${percent(thresholds.demotionThreshold)} over ${thresholds.driftWindow}`,
      judged ? recent.confidentAgreement >= thresholds.demotionThreshold : null));
  }
  if (routing.auto + routing.human > 0) {
    rows.push(evidenceRow('Cases decided automatically',
      `${count(routing.auto)} of ${count(routing.auto + routing.human)} (${percent(routing.automationRate)})`,
      `${percent(thresholds.humanSampleRate)} of confident cases audited by people`, null));
  }
  return section('Evidence', table(null, ['Measure', 'Measured', 'Required', 'Met'], rows));
}

/** The share of checked cases whose rule may decide on its own. */
function expectedAutomation({ scorecard, ruleEvidence }) {
  const automated = ruleEvidence.filter((rule) => rule.automated).reduce((sum, rule) => sum + rule.decisions, 0);
  return scorecard.live.scored === 0 ? 0 : automated / scorecard.live.scored;
}

function evidenceRow(label, measured, required, met) {
  const status = met === null ? '' : met ? 'yes' : 'no';
  return h('tr', null,
    h('th', { scope: 'row' }, label),
    h('td', { class: 'num' }, measured),
    h('td', null, required),
    h('td', { class: met === null ? null : met ? 'met' : 'unmet' }, status));
}

function readinessSection(scorecard) {
  if (!scorecard.readiness) {
    return null;
  }
  if (scorecard.readiness.ready) {
    return section('Graduation readiness', h('p', { class: 'met' }, 'Meets every graduation threshold.'));
  }
  return section('Graduation readiness',
    h('p', null, 'Graduation is blocked because:'),
    h('ul', { class: 'blockers' }, scorecard.readiness.blockers.map((blocker) => h('li', null, blocker))));
}

function challengerSection(scorecard) {
  const challenger = scorecard.challenger;
  if (!challenger) {
    return null;
  }
  const backtest = challenger.backtest;
  return section(`Challenger v${challenger.version}`,
    h('dl', { class: 'facts' },
      fact('Status', challenger.status + (challenger.statusReason ? ` — ${challenger.statusReason}` : '')),
      fact('Trained', `${dateTime(challenger.createdAt)} on ${count(challenger.trainedOn)} decisions`),
      fact('Rules', count(challenger.rules)),
      fact('Inputs used', challenger.features.length ? challenger.features.join(', ') : 'none'),
      fact('Backtest', `trained on the oldest ${count(backtest.trainSize)}, scored on the newest ${count(backtest.testSize)}`),
      fact('Backtest agreement', `${percent(backtest.agreement)} overall, ${percent(backtest.confidentAgreement)} when confident`),
      fact('Backtest confident share', percent(backtest.confidentCoverage))));
}

function fact(label, value) {
  return [h('dt', null, label), h('dd', null, value)];
}

function rulesSection(detail) {
  const rules = detail.rules;
  if (!rules) {
    return null;
  }
  const minConfidence = detail.thresholds.minConfidence;
  const headers = ['Rule', ...rules.inputs.map((input) => input.name), 'Decision', 'Confidence', 'Support', 'Checked by people', 'Automated'];
  const evidence = new Map(detail.ruleEvidence.map((rule) => [rule.ruleId, rule]));
  const rows = rules.rules.map((rule) => h('tr', null,
    h('th', { scope: 'row' }, rule.id),
    rule.tests.map((test) => h('td', null, test === '-' ? 'any' : h('code', null, test))),
    h('td', null, literal(rule.outcome)),
    h('td', { class: 'num' }, percent(rule.confidence)),
    h('td', { class: 'num' }, count(rule.support)),
    h('td', { class: 'num' }, checkedByPeople(evidence.get(rule.id))),
    h('td', null, evidence.get(rule.id)?.automated ? 'yes' : 'no')));
  const { minRuleDecisions, agreementThreshold } = detail.thresholds;
  return section('Rules',
    table(`A rule decides on its own only with ${percent(minConfidence)} confidence and ${minRuleDecisions} checked decisions `
      + `at ${percent(agreementThreshold)} agreement. Values never seen before always go to a person.`, headers, rows));
}

const checkedByPeople = (evidence) => (evidence?.decisions ? `${count(evidence.agreed)} of ${count(evidence.decisions)}` : '—');

function disagreementsSection(detail) {
  if (!detail.scorecard.challenger) {
    return null;
  }
  if (detail.disagreements.length === 0) {
    return section('Recent disagreements', h('p', { class: 'empty' }, 'No disagreements so far.'));
  }
  const rows = detail.disagreements.map((case_) => h('tr', null,
    h('td', null, dateTime(case_.decidedAt)),
    h('td', null, h('ul', { class: 'inputs' },
      Object.entries(case_.inputs).map(([name, value]) => h('li', null, h('code', null, name), ` ${JSON.stringify(value)}`)))),
    h('td', null, literal(case_.humanDecision), case_.decidedBy ? ` (${case_.decidedBy})` : ''),
    h('td', null, literal(case_.predicted)),
    h('td', { class: 'num' }, percent(case_.confidence)),
    h('td', null, case_.ruleId ?? '—'),
    h('td', null, reviewCell(detail, case_))));
  return section('Recent disagreements',
    table(null, ['Decided', 'Inputs', 'Person decided', 'Challenger predicted', 'Confidence', 'Rule', 'Who was right'], rows));
}

const REVIEW_LABELS = { PERSON: 'The person', CHALLENGER: 'The challenger' };

/** The second opinion on a disagreement: its result, or the buttons to give one. Only confident cases need it. */
function reviewCell(detail, case_) {
  if (case_.review) {
    return `${REVIEW_LABELS[case_.review]} (${case_.reviewedBy})`;
  }
  if (case_.confidence < detail.thresholds.minConfidence) {
    return 'no review needed';
  }
  const id = taskId(detail.scorecard.task);
  return Object.entries(REVIEW_LABELS).map(([right, label]) =>
    actionButton(`review:${case_.userTaskKey}:${right}`, label, !isOperator(), () => review(id, case_, right, label)));
}

function policySection(detail) {
  if (!detail.policy) {
    return section('Policy', h('p', { class: 'empty' },
      'No policy is configured, so Understudy only counts this task. Add it under understudy.tasks to start learning.'));
  }
  return section('Policy',
    h('dl', { class: 'facts' },
      fact('Inputs (allow-list)', detail.policy.inputs.join(', ')),
      detail.policy.learnFrom ? fact('Learns from', `tasks created since ${new Date(detail.policy.learnFrom).toLocaleString()}`) : null,
      fact(detail.policy.outcomes.length > 1 ? 'Decision variables' : 'Decision variable', detail.policy.outcomes.join(', '))));
}

// ---- actions ----------------------------------------------------------------------------------

function actionBar(detail) {
  const scorecard = detail.scorecard;
  const challenger = scorecard.challenger;
  const id = taskId(scorecard.task);
  const graduatable = scorecard.stage === 'READY' || (scorecard.stage === 'DEMOTED' && scorecard.readiness?.ready);
  const hasProposal = challenger && (challenger.status === 'GRADUATED' || challenger.status === 'DEMOTED');
  const paused = scorecard.stage === 'PAUSED';
  const graduated = scorecard.stage === 'GRADUATED' || paused;
  // Changes need the operator role; viewers see them disabled and are told why.
  const viewer = !isOperator();
  return h('div', null,
    h('div', { class: 'actions', role: 'group', 'aria-label': 'Actions' },
      actionButton('train', 'Train challenger', viewer || !detail.policy || graduated, () => train(id, challenger)),
      actionButton('dmn', 'Download DMN', !challenger, () => download(taskPath(id, '/challenger.dmn'), 'DMN downloaded.')),
      actionButton('graduate', 'Graduate', viewer || !graduatable, () => graduate(id, challenger), 'primary'),
      actionButton('proposal', 'Download proposal', !hasProposal,
        () => download(taskPath(id, '/graduation.zip'), 'Graduation proposal downloaded.')),
      actionButton('pull-request', 'Open pull request', viewer || !hasProposal, () => openPullRequest(id)),
      actionButton('evidence', 'Download evidence', !challenger,
        () => download(taskPath(id, '/evidence.zip'), 'Evidence pack downloaded.')),
      actionButton('deploy', 'Deploy', viewer || !graduated, () => deploy(id, challenger)),
      paused ? actionButton('confirm-process', 'Confirm process', viewer, () => confirmProcess(id, challenger), 'primary') : null,
      actionButton('demote', 'Demote', viewer || !graduated, () => demote(id, challenger), 'danger')),
    viewer ? h('p', { class: 'hint' },
      'You can view and download. Training, graduating, deploying and demoting need the operator role.') : null);
}

function actionButton(key, label, disabled, run, variant = '') {
  return h('button', {
    type: 'button',
    class: `button ${variant}`.trim(),
    'data-key': `action:${key}`,
    disabled,
    onclick: () => runAction(run),
  }, label);
}

/**
 * Runs one action at a time; its outcome is announced, then everything is reloaded. Buttons stay
 * enabled while it runs (further clicks are ignored), so keyboard focus is never dropped.
 */
async function runAction(run) {
  if (state.busy) {
    return;
  }
  state.busy = true;
  const panel = document.getElementById('detail');
  panel.setAttribute('aria-busy', 'true');
  try {
    const message = await run();
    if (message) {
      clearError();
      notify(message);
    }
  } catch (error) {
    showError(error, 'action');
  } finally {
    state.busy = false;
    panel.removeAttribute('aria-busy');
    await refresh();
  }
}

async function train(id, challenger) {
  if (challenger && !await confirmAction({
    title: 'Train a new challenger?',
    message: `Challenger v${challenger.version + 1} will replace v${challenger.version} and start collecting shadow evidence from zero.`,
    confirmLabel: 'Train',
  })) {
    return null;
  }
  const trained = await (await api(taskPath(id, '/challengers'), { method: 'POST' })).json();
  return `Challenger v${trained.version} trained on ${count(trained.trainedOn)} decisions; it now predicts in shadow mode.`;
}

async function graduate(id, challenger) {
  if (!await confirmAction({
    title: `Graduate challenger v${challenger.version}?`,
    message: 'Understudy generates the rewritten process, the child process, the DMN decision and GRADUATION.md, '
      + 'and marks the challenger graduated. Nothing is deployed until you choose Deploy.',
    confirmLabel: 'Graduate',
  })) {
    return null;
  }
  const proposal = await (await api(taskPath(id, '/graduation'), { method: 'POST' })).json();
  return `Challenger v${proposal.challengerVersion} graduated. Download the proposal, review it, then deploy. ${proposal.deploymentHint}`;
}

async function openPullRequest(id) {
  if (!await confirmAction({
    title: 'Open a pull request?',
    message: 'The proposal is committed to a new branch of the configured GitHub repository and opened for review there. '
      + 'Nothing is deployed.',
    confirmLabel: 'Open pull request',
  })) {
    return null;
  }
  const { url } = await (await api(taskPath(id, '/graduation/pull-request'), { method: 'POST' })).json();
  return `Pull request opened: ${url}`;
}

async function deploy(id, challenger) {
  if (!await confirmAction({
    title: `Deploy challenger v${challenger.version}?`,
    message: 'The DMN decision, the child process and the rewritten process are deployed to the Camunda cluster '
      + 'in one deployment. New process instances then decide confident cases automatically.',
    confirmLabel: 'Deploy',
  })) {
    return null;
  }
  const deployment = await (await api(taskPath(id, '/graduation/deployment'), { method: 'POST' })).json();
  const resources = deployment.resources.map((resource) => `${resource.id} v${resource.version}`).join(', ');
  return `Deployed as deployment ${deployment.deploymentKey}: ${resources}.`;
}

async function confirmProcess(id, challenger) {
  const { processVersion, reason } = challenger.pause;
  if (!await confirmAction({
    title: `Does the decision still fit process version ${processVersion}?`,
    message: `Paused because ${reason}. Confirm only if the decision's inputs still mean the same and the same kind of `
      + 'cases arrive. Confident cases are then decided automatically again. If not, demote the challenger.',
    confirmLabel: 'It still fits',
  })) {
    return null;
  }
  await api(taskPath(id, '/process-confirmation'), { method: 'POST', body: { processVersion } });
  return `Process version ${processVersion} confirmed: challenger v${challenger.version} decides confident cases again.`;
}

async function demote(id, challenger) {
  const answer = await confirmAction({
    title: `Demote challenger v${challenger.version}?`,
    message: 'From the next case on, people decide every case again. Nothing is redeployed; the challenger keeps '
      + 'predicting in shadow mode and can graduate again.',
    confirmLabel: 'Demote',
    danger: true,
    askReason: true,
  });
  if (!answer) {
    return null;
  }
  await api(taskPath(id, '/demotion'), { method: 'POST', body: { reason: answer.reason } });
  return `Challenger v${challenger.version} demoted: people decide every case again.`;
}

async function review(id, case_, right, label) {
  const answer = await confirmAction({
    title: `${label} was right?`,
    message: `The person decided ${literal(case_.humanDecision)}, the challenger predicted ${literal(case_.predicted)}. `
      + 'Your review is final, is recorded with your name and counts in the evidence.',
    confirmLabel: 'Save review',
    askReason: true,
  });
  if (!answer) {
    return null;
  }
  await api(taskPath(id, `/disagreements/${case_.userTaskKey}/review`), { method: 'POST', body: { right, note: answer.reason } });
  return 'Review saved.';
}

async function download(path, message) {
  const response = await api(path);
  const blob = await response.blob();
  const disposition = response.headers.get('Content-Disposition') || '';
  const fileName = /filename="([^"]+)"/.exec(disposition)?.[1] ?? 'understudy-download';
  const url = URL.createObjectURL(blob);
  const link = h('a', { href: url, download: fileName, hidden: true });
  document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 0);
  return message;
}

/** Resolves to null when cancelled, otherwise to {reason} (empty object when no reason is asked). */
function confirmAction({ title, message, confirmLabel, danger = false, askReason = false }) {
  const dialog = document.getElementById('confirm');
  const form = document.getElementById('confirm-form');
  const reasonField = document.getElementById('reason-field');
  const reason = document.getElementById('confirm-reason');
  const reasonError = document.getElementById('reason-error');
  const ok = document.getElementById('confirm-ok');
  const cancel = document.getElementById('confirm-cancel');

  document.getElementById('confirm-title').textContent = title;
  document.getElementById('confirm-message').textContent = message;
  ok.textContent = confirmLabel;
  ok.className = `button ${danger ? 'danger' : 'primary'}`;
  reasonField.hidden = !askReason;
  reason.value = '';
  reasonError.hidden = true;
  reason.removeAttribute('aria-invalid');
  reason.setAttribute('aria-describedby', 'reason-error');

  return new Promise((resolve) => {
    const finish = (result) => {
      form.onsubmit = null;
      cancel.onclick = null;
      dialog.oncancel = null;
      dialog.close();
      resolve(result);
    };
    form.onsubmit = (event) => {
      event.preventDefault();
      if (!askReason) {
        finish({});
        return;
      }
      const text = reason.value.trim();
      if (!text) {
        reasonError.hidden = false;
        reason.setAttribute('aria-invalid', 'true');
        reason.focus();
        return;
      }
      finish({ reason: text });
    };
    cancel.onclick = () => finish(null);
    dialog.oncancel = (event) => {
      event.preventDefault();
      finish(null);
    };
    dialog.showModal();
    (askReason ? reason : cancel).focus();
  });
}

// ---- messages ---------------------------------------------------------------------------------

function showError(error, source) {
  const problem = error instanceof ApiError ? error : new ApiError(0, { title: 'Something went wrong', detail: error.message });
  const box = document.getElementById('error');
  box.replaceChildren(h('div', null,
    h('strong', null, problem.title),
    problem.detail ? h('p', null, problem.detail) : null,
    problem.reasons.length ? h('ul', null, problem.reasons.map((reason) => h('li', null, reason))) : null));
  box.hidden = false;
  state.errorSource = source;
  if (source === 'action') {
    notify('');
  }
}

function clearError() {
  const box = document.getElementById('error');
  box.hidden = true;
  box.replaceChildren();
  state.errorSource = null;
}

function notify(message) {
  document.getElementById('notice').textContent = message;
}

// ---- formatting -------------------------------------------------------------------------------

function percent(ratio) {
  return ratio === null || ratio === undefined ? '—' : `${(ratio * 100).toFixed(1)}%`;
}

function count(value) {
  return Number(value).toLocaleString();
}

function duration(seconds) {
  if (seconds === null || seconds === undefined) {
    return '—';
  }
  const units = [['d', 86400], ['h', 3600], ['m', 60], ['s', 1]];
  const parts = [];
  let rest = seconds;
  for (const [unit, size] of units) {
    const amount = Math.floor(rest / size);
    rest -= amount * size;
    if (amount > 0 || (unit === 's' && parts.length === 0)) {
      parts.push(`${amount}${unit}`);
    }
  }
  return parts.slice(0, 2).join(' ');
}

function dateTime(iso) {
  return iso ? new Date(iso).toLocaleString() : '—';
}

/** Decisions are stored as JSON literals ("APPROVE", 2500, true); strings are shown without quotes, several variables by name. */
function literal(text) {
  if (text === null || text === undefined) {
    return '—';
  }
  try {
    const value = JSON.parse(text);
    if (value !== null && typeof value === 'object') {
      return Object.entries(value).map(([name, part]) => `${name}: ${part ?? '—'}`).join(', ');
    }
    return typeof value === 'string' ? value : text;
  } catch {
    return text;
  }
}

// ---- selection --------------------------------------------------------------------------------

function selectionFromHash() {
  const hash = window.location.hash.slice(1);
  if (!hash) {
    return null;
  }
  try {
    return decodeURIComponent(hash);
  } catch {
    return null;
  }
}

function select(id) {
  if (id === state.selected) {
    return;
  }
  history.replaceState(null, '', `#${encodeURIComponent(id)}`);
  state.selected = id;
  state.detail = null;
  state.detailMissing = false;
  renderIfChanged();
  refresh();
}

document.getElementById('sign-out').addEventListener('click', signOut);
window.addEventListener('hashchange', () => {
  const id = selectionFromHash();
  if (id && id !== state.selected) {
    select(id);
  }
});

document.addEventListener('visibilitychange', () => {
  if (!document.hidden) {
    refresh();
  }
});

refresh().then(scheduleRefresh);
