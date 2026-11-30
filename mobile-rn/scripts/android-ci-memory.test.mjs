import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { configure, memoryBudget, profile, run } from './android-ci-memory.mjs';
const require = createRequire(import.meta.url);
const { load } = require('js-yaml');

function fixture() {
  const prefix = join(tmpdir(), 'android-ci-memory-test-');
  const directory = mkdtempSync(prefix);
  return {
    directory,
    close() {
      assert.ok(resolve(directory).startsWith(resolve(prefix)));
      rmSync(directory, { recursive: true, force: true });
    },
  };
}

test('EOF without newline cannot swallow JVM settings or change app properties (real Java parser)', () => {
  const f = fixture();
  try {
    const input =
      'org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m\r\norg.gradle.parallel=true\r\norg.gradle.workers.max=2\r\nhermesEnabled=true';
    const output = configure(input, 15 * 1024);
    assert.equal(configure(output, 15 * 1024), output);
    assert.equal(output.match(/^org.gradle.jvmargs=/gm).length, 1);
    const properties = join(f.directory, 'gradle.properties');
    writeFileSync(properties, output);
    const java = join(f.directory, 'CheckProperties.java');
    writeFileSync(
      java,
      `import java.util.*;import java.io.*;
      class CheckProperties { public static void main(String[] args)throws Exception {
        var p=new Properties();try(var in=new FileInputStream(args[0])){p.load(in);}
        if(!p.getProperty("org.gradle.jvmargs").startsWith("-Xmx4096m ")
          || !"true".equals(p.getProperty("hermesEnabled"))
          || !"1".equals(p.getProperty("org.gradle.workers.max"))
          || !"false".equals(p.getProperty("org.gradle.parallel"))
          || !"in-process".equals(p.getProperty("kotlin.compiler.execution.strategy"))) throw new AssertionError();
      }}
    `,
    );
    const result = spawnSync('java', [java, properties], {
      encoding: 'utf8',
      timeout: 30000,
    });
    assert.equal(result.status, 0, result.stderr);
  } finally {
    f.close();
  }
});

test('memory configuration preserves native security/optimization settings and replaces duplicate keys', () => {
  const input =
    'org.gradle.jvmargs=-Xmx2g\n org.gradle.jvmargs = -Xmx6g\norg.gradle.parallel : true\nandroid.enableMinifyInReleaseBuilds=true\nandroid.enableShrinkResourcesInReleaseBuilds=true\nandroid.newDsl=false';
  const result = configure(input, 15 * 1024);
  assert.equal(result.match(/^org.gradle.jvmargs=/gm).length, 1);
  for (const line of [
    'android.enableMinifyInReleaseBuilds=true',
    'android.enableShrinkResourcesInReleaseBuilds=true',
    'android.newDsl=false',
  ])
    assert.ok(result.includes(line));
});

test('cgroup/host limits select a bounded profile without treating swap as RAM', () => {
  const gib = 1024 ** 3;
  assert.equal(memoryBudget(16 * gib, ['max', '8589934592']), 8192);
  assert.equal(memoryBudget(8 * gib, ['max', String(2 ** 62)]), 8192);
  assert.equal(profile(8192).heap, 2048);
  assert.equal(profile(15 * 1024).heap, 4096);
  assert.throws(() => profile(6 * 1024), /effective RAM/);
});

test('build wrapper preserves failures and records memory even after unsuccessful compilation', async () => {
  const f = fixture();
  try {
    writeFileSync(
      join(f.directory, 'gradle.properties'),
      configure('hermesEnabled=true', 15 * 1024),
    );
    const output = join(f.directory, 'metrics', 'build.json');
    const code = await run(
      process.execPath,
      [
        '-e',
        'if(process.env.NODE_OPTIONS!=="--max-old-space-size=2048")process.exit(9);process.exit(7)',
      ],
      output,
      {
        directory: f.directory,
        measure: () => ({
          availableMiB: 10000,
          totalProcessRssMiB: 3000,
          cgroupOomKills: 0,
        }),
      },
    );
    assert.equal(code, 7);
    assert.equal(JSON.parse(readFileSync(output)).exitCode, 7);
  } finally {
    f.close();
  }
});

test('a runner OOM kill cannot turn into a successful build result', async () => {
  const f = fixture();
  try {
    writeFileSync(
      join(f.directory, 'gradle.properties'),
      configure('hermesEnabled=true', 15 * 1024),
    );
    let samples = 0;
    const output = join(f.directory, 'memory.json');
    const code = await run(
      process.execPath,
      ['-e', 'process.exit(0)'],
      output,
      {
        directory: f.directory,
        measure: () => ({
          availableMiB: 10000,
          totalProcessRssMiB: 3000,
          cgroupOomKills: samples++ === 0 ? 0 : 1,
        }),
      },
    );
    assert.equal(code, 1);
    assert.equal(JSON.parse(readFileSync(output)).oomKills, 1);
  } finally {
    f.close();
  }
});

test('debug/release both enforce the same budget and retain native verification gates', () => {
  const workflow = load(
    readFileSync('../.github/workflows/mobile-rn-checks.yml', 'utf8'),
  );
  const steps = workflow.jobs.android.steps;
  const builds = steps.filter((s) => s.run?.includes(' run -- ./gradlew'));
  assert.equal(builds.length, 2);
  for (const build of builds) {
    for (const flag of [
      '--max-workers=1',
      '--no-parallel',
      '--no-daemon',
      '-Pkotlin.compiler.execution.strategy=in-process',
      '-I ../scripts/android-ci-memory.init.gradle',
    ])
      assert.ok(build.run.includes(flag), flag);
    assert.doesNotMatch(build.run, /max-workers=2|\s-x\s/);
  }
  for (const check of [
    'check-android-manifest.mjs',
    'check-android-r8.mjs',
    'ReleaseIdentity.java inspect',
    'android-cold-start.mjs',
  ])
    assert.ok(JSON.stringify(steps).includes(check), check);
});
