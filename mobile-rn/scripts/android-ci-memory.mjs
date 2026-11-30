import { readFileSync, writeFileSync, mkdirSync, readdirSync } from 'node:fs';
import { totalmem } from 'node:os';
import { join, resolve } from 'node:path';
import { spawn } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const mib = 1024 * 1024;
const managed =
  /^(?:org\.gradle\.(?:jvmargs|workers\.max|parallel|daemon)|kotlin\.(?:daemon\.jvmargs|compiler\.execution\.strategy)|ekspersiz\.ci\.nodeHeapMiB)$/;
function optional(path) {
  try {
    return readFileSync(path, 'utf8').trim();
  } catch {
    return '';
  }
}
export function memoryBudget(hostBytes, limits) {
  return Math.floor(
    Math.min(
      hostBytes,
      ...limits.filter((v) => /^\d+$/.test(v) && Number(v) > 0).map(Number),
    ) / mib,
  );
}
export function profile(budgetMiB) {
  if (budgetMiB < 7 * 1024)
    throw new Error('Android CI requires at least 7 GiB of effective RAM.');
  return budgetMiB >= 12 * 1024
    ? { heap: 4096, metaspace: 1024, kotlin: 1536, kotlinMeta: 512, node: 2048 }
    : { heap: 2048, metaspace: 768, kotlin: 1024, kotlinMeta: 384, node: 1024 };
}
export function configure(contents, budgetMiB) {
  const p = profile(budgetMiB);
  const lines = contents
    .split(/\r?\n/)
    .filter((line) => !managed.test(line.trim().split(/\s*[:=]\s*/, 1)[0]));
  // Expo's properties writer does not guarantee a final newline. Never append raw text to it.
  return `${lines.join('\n').trimEnd()}\n\n${[
    `org.gradle.jvmargs=-Xmx${p.heap}m -XX:MaxMetaspaceSize=${p.metaspace}m -Dfile.encoding=UTF-8 -Dkotlin.daemon.jvm.options=-Xmx${p.kotlin}m,-XX:MaxMetaspaceSize=${p.kotlinMeta}m`,
    'org.gradle.workers.max=1',
    'org.gradle.parallel=false',
    'org.gradle.daemon=false',
    'kotlin.compiler.execution.strategy=in-process',
    `kotlin.daemon.jvmargs=-Xmx${p.kotlin}m -XX:MaxMetaspaceSize=${p.kotlinMeta}m`,
    `ekspersiz.ci.nodeHeapMiB=${p.node}`,
  ].join('\n')}\n`;
}
function snapshot() {
  const mem = optional('/proc/meminfo');
  let rss = 0;
  for (const pid of readdirSync('/proc').filter((p) => /^\d+$/.test(p))) {
    rss += Number(
      optional(`/proc/${pid}/status`).match(/^VmRSS:\s+(\d+)/m)?.[1] ?? 0,
    );
  }
  return {
    availableMiB: Math.floor(
      Number(mem.match(/^MemAvailable:\s+(\d+)/m)?.[1] ?? 0) / 1024,
    ),
    totalProcessRssMiB: Math.floor(rss / 1024),
    cgroupOomKills: Number(
      optional('/sys/fs/cgroup/memory.events').match(
        /^oom_kill\s+(\d+)/m,
      )?.[1] ?? 0,
    ),
  };
}
export async function run(
  command,
  args,
  output,
  { directory = process.cwd(), measure = snapshot } = {},
) {
  const properties = readFileSync(join(directory, 'gradle.properties'), 'utf8');
  const nodeHeap = properties.match(/^ekspersiz\.ci\.nodeHeapMiB=(\d+)$/m)?.[1];
  if (!nodeHeap)
    throw new Error('Configure Android CI memory before starting Gradle.');
  const initial = measure();
  const stats = {
    minAvailableMiB: initial.availableMiB,
    peakTotalProcessRssMiB: initial.totalProcessRssMiB,
    oomKills: 0,
  };
  const sample = () => {
    const next = measure();
    stats.minAvailableMiB = Math.min(stats.minAvailableMiB, next.availableMiB);
    stats.peakTotalProcessRssMiB = Math.max(
      stats.peakTotalProcessRssMiB,
      next.totalProcessRssMiB,
    );
    stats.oomKills = Math.max(
      stats.oomKills,
      next.cgroupOomKills - initial.cgroupOomKills,
    );
  };
  const timer = setInterval(sample, 5000);
  let code = 1;
  try {
    code = await new Promise((done, reject) => {
      const child = spawn(command, args, {
        cwd: directory,
        stdio: 'inherit',
        env: {
          ...process.env,
          NODE_OPTIONS: `--max-old-space-size=${nodeHeap}`,
          CMAKE_BUILD_PARALLEL_LEVEL: '1',
        },
      });
      child.on('error', reject);
      child.on('exit', (exitCode) => done(exitCode ?? 1));
    });
  } finally {
    clearInterval(timer);
    sample();
    if (code === 0 && stats.oomKills > 0) code = 1;
    mkdirSync(resolve(output, '..'), { recursive: true });
    writeFileSync(
      output,
      JSON.stringify({ ...stats, exitCode: code }, null, 2) + '\n',
    );
    // Sum of process RSS is conservative (shared pages may be counted twice), not unique memory.
    console.log('CI_MEMORY_SUMMARY', JSON.stringify(stats));
  }
  return code;
}
if (
  process.argv[1] &&
  import.meta.url === pathToFileURL(process.argv[1]).href
) {
  const [mode, ...args] = process.argv.slice(2);
  if (mode === 'configure') {
    const budget = memoryBudget(totalmem(), [
      optional('/sys/fs/cgroup/memory.max'),
      optional('/sys/fs/cgroup/memory/memory.limit_in_bytes'),
    ]);
    const path = join(args[0] ?? 'android', 'gradle.properties');
    const contents = configure(readFileSync(path, 'utf8'), budget);
    writeFileSync(path, contents);
    console.log(
      'CI_MEMORY_BUDGET',
      JSON.stringify({
        effectiveMiB: budget,
        ...profile(budget),
        workers: 1,
        parallel: false,
      }),
    );
    console.log(
      contents
        .split('\n')
        .filter((line) => managed.test(line.split('=')[0]))
        .join('\n'),
    );
  } else if (mode === 'run' && args[0] === '--' && args[1]) {
    process.exitCode = await run(
      args[1],
      args.slice(2),
      '../release-artifacts/android-memory/build.json',
    );
  } else
    throw new Error(
      'Use configure <android-directory> or run -- <command> <args>.',
    );
}
