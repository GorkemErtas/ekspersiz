import { spawnSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// The former Expo/Zod exception expired on 2026-11-30. All high/critical findings
// now fail regardless of package, advisory or clock. Never use audit fix --force.
export function evaluateAudit(report) {
  if (
    report?.error ||
    report?.auditReportVersion !== 2 ||
    !report.vulnerabilities ||
    !report.metadata?.vulnerabilities
  )
    throw new Error('npm audit did not return a valid registry report.');
  const blocked = [];
  for (const [name, finding] of Object.entries(report.vulnerabilities)) {
    if (!['high', 'critical'].includes(finding.severity)) continue;
    blocked.push(name);
  }
  return { accepted: [], blocked, counts: report.metadata.vulnerabilities };
}

if (
  process.argv[1] &&
  import.meta.url === pathToFileURL(process.argv[1]).href
) {
  try {
    if (!process.env.npm_execpath)
      throw new Error('Run through npm run audit:ci.');
    const registry = spawnSync(
      process.execPath,
      [process.env.npm_execpath, 'ping'],
      {
        encoding: 'utf8',
        timeout: 30_000,
      },
    );
    if (registry.error || registry.status !== 0)
      throw new Error(
        'npm registry is unreachable; a clean audit cannot be asserted.',
      );
    const result = spawnSync(
      process.execPath,
      [process.env.npm_execpath, 'audit', '--package-lock-only', '--json'],
      { encoding: 'utf8', timeout: 120_000, maxBuffer: 10 * 1024 * 1024 },
    );
    if (result.error || ![0, 1].includes(result.status))
      throw new Error(
        result.error?.message ?? result.stderr ?? 'npm audit failed.',
      );
    const report = JSON.parse(result.stdout);
    const decision = evaluateAudit(report);
    mkdirSync('coverage', { recursive: true });
    writeFileSync(
      'coverage/npm-audit.json',
      JSON.stringify({ report, decision }, null, 2),
    );
    console.log(JSON.stringify(decision, null, 2));
    if (decision.blocked.length) process.exitCode = 1;
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
