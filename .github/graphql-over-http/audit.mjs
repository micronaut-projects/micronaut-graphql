// Runs the GraphQL over HTTP server audits of graphql-http against a running server, prints the
// result of each audit, and exits with status 1 when a MUST audit fails. SHOULD and MAY audits
// that fail are reported and do not fail the run.
//
// Usage: node audit.mjs [url]   (default: $GRAPHQL_URL, or http://localhost:8080/graphql)
import { appendFileSync } from 'node:fs';
import { auditServer } from 'graphql-http';

const url = process.argv[2] ?? process.env.GRAPHQL_URL ?? 'http://localhost:8080/graphql';
const REQUIREMENTS = ['MUST', 'SHOULD', 'MAY'];

const results = await auditServer({ url });

const summary = Object.fromEntries(REQUIREMENTS.map((requirement) => [requirement, { passed: 0, failed: 0 }]));
const failures = [];
for (const result of results) {
  const requirement = REQUIREMENTS.find((r) => result.name.startsWith(r)) ?? 'MAY';
  if (result.status === 'ok') {
    summary[requirement].passed++;
  } else {
    summary[requirement].failed++;
    failures.push({ requirement, result, body: await responseBody(result.response) });
  }
}

const lines = [`GraphQL over HTTP audits of ${url}: ${results.length} audits`, ''];
for (const requirement of REQUIREMENTS) {
  const { passed, failed } = summary[requirement];
  lines.push(`${requirement.padEnd(6)} ${String(passed).padStart(3)} passed ${String(failed).padStart(3)} failed`);
}
for (const requirement of REQUIREMENTS) {
  const failed = failures.filter((f) => f.requirement === requirement);
  if (failed.length === 0) {
    continue;
  }
  lines.push('', `Failed ${requirement} audits:`);
  for (const { result, body } of failed) {
    lines.push(`  [${result.id}] ${result.name}`);
    lines.push(`      ${result.reason}`);
    if (result.response) {
      lines.push(`      response: ${result.response.status} ${result.response.headers.get('content-type') ?? ''} ${body}`);
    }
  }
}
console.log(lines.join('\n'));

if (process.env.GITHUB_STEP_SUMMARY) {
  const markdown = ['## GraphQL over HTTP audits', '', '| Requirement | Passed | Failed |', '| --- | --- | --- |'];
  for (const requirement of REQUIREMENTS) {
    markdown.push(`| ${requirement} | ${summary[requirement].passed} | ${summary[requirement].failed} |`);
  }
  if (failures.length > 0) {
    markdown.push('', '| Audit | Reason |', '| --- | --- |');
    for (const { result } of failures) {
      markdown.push(`| \`${result.id}\` ${escape(result.name)} | ${escape(result.reason)} |`);
    }
  }
  appendFileSync(process.env.GITHUB_STEP_SUMMARY, markdown.join('\n') + '\n');
}

if (summary.MUST.failed > 0) {
  console.error(`\n${summary.MUST.failed} MUST audit(s) failed`);
  process.exit(1);
}

async function responseBody(response) {
  if (!response) {
    return '';
  }
  try {
    const text = await response.clone().text();
    return text.length > 300 ? `${text.slice(0, 300)}...` : text;
  } catch {
    // the audit already read the body
    return '';
  }
}

function escape(text) {
  return String(text).replaceAll('|', '\\|').replaceAll('\n', ' ');
}
