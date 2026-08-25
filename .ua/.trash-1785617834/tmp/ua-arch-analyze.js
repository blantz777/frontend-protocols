#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

function fail(msg) {
  console.error(msg);
  process.exit(1);
}

const [, , inputPath, outputPath] = process.argv;
if (!inputPath || !outputPath) {
  fail('Usage: node ua-arch-analyze.js <input.json> <output.json>');
}

let input;
try {
  input = JSON.parse(fs.readFileSync(inputPath, 'utf8'));
} catch (e) {
  fail('Failed to read/parse input JSON: ' + e.message);
}

const fileNodes = input.fileNodes || [];
const importEdges = input.importEdges || [];
const allEdges = input.allEdges || [];

if (fileNodes.length === 0) fail('No fileNodes provided');

// ---------- A. Directory Grouping ----------

function dirOf(fp) {
  const idx = fp.lastIndexOf('/');
  return idx === -1 ? '' : fp.slice(0, idx);
}

const filePaths = fileNodes.map(n => n.filePath || n.name || '');

function commonPrefix(paths) {
  if (paths.length === 0) return '';
  const split = paths.map(p => p.split('/'));
  const first = split[0];
  let prefixLen = 0;
  for (let i = 0; i < first.length - 1; i++) { // -1: don't include filename itself
    const seg = first[i];
    if (split.every(s => s[i] === seg)) {
      prefixLen = i + 1;
    } else {
      break;
    }
  }
  return first.slice(0, prefixLen).join('/');
}

const prefix = commonPrefix(filePaths);
const prefixSegs = prefix ? prefix.split('/').length : 0;

function groupForPath(fp) {
  const segs = fp.split('/');
  if (segs.length - 1 > prefixSegs) {
    // there's a directory segment after the common prefix
    return segs[prefixSegs];
  }
  // file lives directly in the prefix dir (or no subdirectory) -> group by first dir segment
  if (segs.length > 1) {
    return segs[0];
  }
  return 'root';
}

// Detect flat structure: true if no file has a directory segment beyond prefix
const hasSubdirs = fileNodes.some(n => {
  const fp = n.filePath || n.name || '';
  const segs = fp.split('/');
  return segs.length - 1 > prefixSegs;
});

function extPattern(name) {
  if (/\.test\.|\.spec\.|_test\.|Test\.java$|test_/.test(name)) return 'test';
  if (/\.config\.|^config\./.test(name)) return 'config';
  const m = name.match(/\.([a-zA-Z0-9]+)$/);
  return m ? m[1] : 'other';
}

const directoryGroups = {};
const idToGroup = {};

for (const n of fileNodes) {
  const fp = n.filePath || n.name || '';
  let group;
  if (!hasSubdirs) {
    group = extPattern(n.name || fp);
  } else {
    group = groupForPath(fp);
  }
  idToGroup[n.id] = group;
  if (!directoryGroups[group]) directoryGroups[group] = [];
  directoryGroups[group].push(n.id);
}

// ---------- B. Node Type Grouping ----------

const nodeTypeGroups = {};
for (const n of fileNodes) {
  const t = n.type || 'file';
  if (!nodeTypeGroups[t]) nodeTypeGroups[t] = [];
  nodeTypeGroups[t].push(n.id);
}

// ---------- C. Import Adjacency Matrix ----------

const fileFanOut = {};
const fileFanIn = {};
const idSet = new Set(fileNodes.map(n => n.id));

for (const e of importEdges) {
  if (!idSet.has(e.source) || !idSet.has(e.target)) continue;
  fileFanOut[e.source] = (fileFanOut[e.source] || 0) + 1;
  fileFanIn[e.target] = (fileFanIn[e.target] || 0) + 1;
}

const groupImportsFrom = {}; // group -> Set(group)
const groupImportedBy = {}; // group -> Set(group)
for (const e of importEdges) {
  if (!idSet.has(e.source) || !idSet.has(e.target)) continue;
  const sg = idToGroup[e.source];
  const tg = idToGroup[e.target];
  if (sg === undefined || tg === undefined) continue;
  if (!groupImportsFrom[sg]) groupImportsFrom[sg] = new Set();
  groupImportsFrom[sg].add(tg);
  if (!groupImportedBy[tg]) groupImportedBy[tg] = new Set();
  groupImportedBy[tg].add(sg);
}

// ---------- D. Cross-Category Dependency Analysis ----------

function typeOf(id) {
  const n = fileNodes.find(x => x.id === id);
  return n ? n.type : undefined;
}
const idToType = {};
for (const n of fileNodes) idToType[n.id] = n.type;

const crossCategoryMap = {}; // key: fromType|toType|edgeType -> count
for (const e of allEdges) {
  const ft = idToType[e.source];
  const tt = idToType[e.target];
  if (!ft || !tt) continue;
  if (ft === tt && ft === 'file') continue; // skip file-file (handled separately), but keep other same-type crossings if meaningful
  const key = ft + '|' + tt + '|' + e.type;
  crossCategoryMap[key] = (crossCategoryMap[key] || 0) + 1;
}
const crossCategoryEdges = Object.entries(crossCategoryMap).map(([key, count]) => {
  const [fromType, toType, edgeType] = key.split('|');
  return { fromType, toType, edgeType, count };
});

// ---------- E. Inter-Group Import Frequency ----------

const interGroupMap = {};
for (const e of importEdges) {
  if (!idSet.has(e.source) || !idSet.has(e.target)) continue;
  const sg = idToGroup[e.source];
  const tg = idToGroup[e.target];
  if (sg === tg) continue;
  const key = sg + '->' + tg;
  interGroupMap[key] = (interGroupMap[key] || 0) + 1;
}
const interGroupImports = Object.entries(interGroupMap).map(([key, count]) => {
  const [from, to] = key.split('->');
  return { from, to, count };
});

// ---------- F. Intra-Group Import Density ----------

const intraGroupDensity = {};
for (const group of Object.keys(directoryGroups)) {
  let internalEdges = 0;
  let totalEdges = 0;
  for (const e of importEdges) {
    if (!idSet.has(e.source) || !idSet.has(e.target)) continue;
    const sg = idToGroup[e.source];
    const tg = idToGroup[e.target];
    if (sg !== group && tg !== group) continue;
    totalEdges++;
    if (sg === group && tg === group) internalEdges++;
  }
  intraGroupDensity[group] = {
    internalEdges,
    totalEdges,
    density: totalEdges > 0 ? +(internalEdges / totalEdges).toFixed(3) : 0
  };
}

// ---------- G. Directory Pattern Matching ----------

const DIR_PATTERNS = [
  [['routes', 'api', 'controllers', 'endpoints', 'handlers'], 'api'],
  [['services', 'core', 'lib', 'domain', 'logic'], 'service'],
  [['models', 'db', 'data', 'persistence', 'repository', 'entities'], 'data'],
  [['components', 'views', 'pages', 'ui', 'layouts', 'screens'], 'ui'],
  [['middleware', 'plugins', 'interceptors', 'guards'], 'middleware'],
  [['utils', 'helpers', 'common', 'shared', 'tools'], 'utility'],
  [['config', 'constants', 'env', 'settings'], 'config'],
  [['__tests__', 'test', 'tests', 'spec', 'specs'], 'test'],
  [['types', 'interfaces', 'schemas', 'contracts', 'dtos'], 'types'],
  [['hooks'], 'hooks'],
  [['store', 'state', 'reducers', 'actions', 'slices'], 'state'],
  [['assets', 'static', 'public'], 'assets'],
  [['migrations'], 'data'],
  [['management', 'commands'], 'config'],
  [['templatetags'], 'utility'],
  [['signals'], 'service'],
  [['serializers'], 'api'],
  [['cmd'], 'entry'],
  [['internal'], 'service'],
  [['pkg'], 'utility'],
  [['dto', 'request', 'response'], 'types'],
  [['entity'], 'data'],
  [['controller'], 'api'],
  [['routers'], 'api'],
  [['composables'], 'service'],
  [['blueprints'], 'api'],
  [['mailers', 'jobs', 'channels'], 'service'],
  [['bin'], 'entry'],
  [['docs', 'documentation', 'wiki'], 'documentation'],
  [['deploy', 'deployment', 'infra', 'infrastructure'], 'infrastructure'],
  [['.github', '.gitlab', '.circleci'], 'ci-cd'],
  [['k8s', 'kubernetes', 'helm', 'charts'], 'infrastructure'],
  [['terraform', 'tf'], 'infrastructure'],
  [['docker'], 'infrastructure'],
  [['sql', 'database', 'schema'], 'data'],
];

// java-specific special-cases handled directly since they involve multi-segment paths
function matchDirPattern(groupName, sampleFilePaths) {
  const lower = groupName.toLowerCase();
  for (const [names, label] of DIR_PATTERNS) {
    if (names.includes(lower)) return label;
  }
  // src/main/java, src/test/java special multi-segment checks
  if (sampleFilePaths.some(p => p.includes('src/main/java'))) {
    if (sampleFilePaths.every(p => p.includes('src/test/java'))) return 'test';
  }
  if (sampleFilePaths.length && sampleFilePaths.every(p => p.includes('src/test/java'))) return 'test';
  return null;
}

const patternMatches = {};
for (const [group, ids] of Object.entries(directoryGroups)) {
  const samplePaths = ids.map(id => {
    const n = fileNodes.find(x => x.id === id);
    return n ? (n.filePath || '') : '';
  });
  const label = matchDirPattern(group, samplePaths);
  if (label) patternMatches[group] = label;
}

// ---------- H. Deployment Topology Detection ----------

const infraFiles = [];
let hasDockerfile = false, hasCompose = false, hasK8s = false, hasTerraform = false, hasCI = false;
for (const n of fileNodes) {
  const fp = (n.filePath || '').toLowerCase();
  const base = (n.name || '').toLowerCase();
  if (/dockerfile/.test(base)) { hasDockerfile = true; infraFiles.push(n.filePath); }
  if (/docker-compose/.test(base)) { hasCompose = true; infraFiles.push(n.filePath); }
  if (/\.tf$|\.tfvars$/.test(base)) { hasTerraform = true; infraFiles.push(n.filePath); }
  if (/k8s|kubernetes|helm/.test(fp)) { hasK8s = true; infraFiles.push(n.filePath); }
  if (/\.github\/workflows|\.gitlab-ci\.yml|jenkinsfile/.test(fp)) { hasCI = true; infraFiles.push(n.filePath); }
}

const deploymentTopology = {
  hasDockerfile, hasCompose, hasK8s, hasTerraform, hasCI,
  infraFiles: [...new Set(infraFiles)]
};

// ---------- I. Data Pipeline Detection ----------

const schemaFiles = [];
const migrationFiles = [];
const dataModelFiles = [];
const apiHandlerFiles = [];

for (const n of fileNodes) {
  const fp = n.filePath || '';
  const base = (n.name || '').toLowerCase();
  const tags = n.tags || [];
  if (/\.sql$/.test(base) || /\.graphql$|\.gql$|\.proto$/.test(base)) schemaFiles.push(fp);
  if (/migrations\//.test(fp)) migrationFiles.push(fp);
  if (tags.includes('data-model') || /models?\//.test(fp) || /entity/i.test(fp)) dataModelFiles.push(fp);
  if (tags.includes('api-handler') || tags.includes('rest-controller') || tags.includes('controller')) apiHandlerFiles.push(fp);
}

const dataPipeline = { schemaFiles, migrationFiles, dataModelFiles, apiHandlerFiles };

// ---------- J. Documentation Coverage ----------

const docFiles = fileNodes.filter(n => n.type === 'document');
const groupsWithDocsSet = new Set();
for (const group of Object.keys(directoryGroups)) {
  const hasReadme = docFiles.some(d => {
    const dp = (d.filePath || '').toLowerCase();
    return dp.includes('/' + group.toLowerCase() + '/') || dp.startsWith(group.toLowerCase() + '/');
  });
  if (hasReadme) groupsWithDocsSet.add(group);
}
const totalGroups = Object.keys(directoryGroups).length;
const groupsWithDocs = groupsWithDocsSet.size;
const undocumentedGroups = Object.keys(directoryGroups).filter(g => !groupsWithDocsSet.has(g));

const docCoverage = {
  groupsWithDocs,
  totalGroups,
  coverageRatio: totalGroups > 0 ? +(groupsWithDocs / totalGroups).toFixed(3) : 0,
  undocumentedGroups
};

// ---------- K. Dependency Direction ----------

const dependencyDirection = [];
const seenPairs = new Set();
for (const { from, to, count } of interGroupImports) {
  const reverseKey = to + '->' + from;
  const reverseEntry = interGroupImports.find(x => x.from === to && x.to === from);
  const reverseCount = reverseEntry ? reverseEntry.count : 0;
  const pairKey = [from, to].sort().join('|');
  if (seenPairs.has(pairKey)) continue;
  seenPairs.add(pairKey);
  if (count > reverseCount) {
    dependencyDirection.push({ dependent: from, dependsOn: to });
  } else if (reverseCount > count) {
    dependencyDirection.push({ dependent: to, dependsOn: from });
  }
}

// ---------- fileStats ----------

const filesPerGroup = {};
for (const [g, ids] of Object.entries(directoryGroups)) filesPerGroup[g] = ids.length;

const nodeTypeCounts = {};
for (const [t, ids] of Object.entries(nodeTypeGroups)) nodeTypeCounts[t] = ids.length;

const fileStats = {
  totalFileNodes: fileNodes.length,
  filesPerGroup,
  nodeTypeCounts
};

// ---------- Output ----------

const output = {
  scriptCompleted: true,
  directoryGroups,
  nodeTypeGroups,
  crossCategoryEdges,
  interGroupImports,
  intraGroupDensity,
  patternMatches,
  deploymentTopology,
  dataPipeline,
  docCoverage,
  dependencyDirection,
  fileStats,
  fileFanIn,
  fileFanOut
};

try {
  fs.writeFileSync(outputPath, JSON.stringify(output, null, 2));
} catch (e) {
  fail('Failed to write output JSON: ' + e.message);
}

console.log('Analysis complete. Output written to ' + outputPath);
process.exit(0);
