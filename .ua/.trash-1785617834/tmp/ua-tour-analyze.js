#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

function fail(msg) {
  process.stderr.write('Error: ' + msg + '\n');
  process.exit(1);
}

const inputPath = process.argv[2];
const outputPath = process.argv[3];

if (!inputPath || !outputPath) {
  fail('Usage: node ua-tour-analyze.js <input.json> <output.json>');
}

let data;
try {
  data = JSON.parse(fs.readFileSync(inputPath, 'utf8'));
} catch (e) {
  fail('Failed to read/parse input file: ' + e.message);
}

const nodes = Array.isArray(data.nodes) ? data.nodes : [];
const edges = Array.isArray(data.edges) ? data.edges : [];
const layers = Array.isArray(data.layers) ? data.layers : [];

const nodeById = new Map();
nodes.forEach(n => nodeById.set(n.id, n));

// ---------- A & B: Fan-in / Fan-out ----------
const fanIn = new Map();
const fanOut = new Map();
nodes.forEach(n => { fanIn.set(n.id, 0); fanOut.set(n.id, 0); });

edges.forEach(e => {
  if (nodeById.has(e.source) && nodeById.has(e.target)) {
    fanOut.set(e.source, (fanOut.get(e.source) || 0) + 1);
    fanIn.set(e.target, (fanIn.get(e.target) || 0) + 1);
  }
});

const fanInRanking = [...fanIn.entries()]
  .map(([id, count]) => ({ id, fanIn: count, name: nodeById.get(id) ? nodeById.get(id).name : id }))
  .sort((a, b) => b.fanIn - a.fanIn)
  .slice(0, 20);

const fanOutRanking = [...fanOut.entries()]
  .map(([id, count]) => ({ id, fanOut: count, name: nodeById.get(id) ? nodeById.get(id).name : id }))
  .sort((a, b) => b.fanOut - a.fanOut)
  .slice(0, 20);

// ---------- C: Entry Point Candidates ----------
const ENTRY_FILENAMES = new Set([
  'index.ts', 'index.js', 'main.ts', 'main.js', 'app.ts', 'app.js', 'server.ts', 'server.js',
  'mod.rs', 'main.go', 'main.py', 'main.rs', 'manage.py', 'app.py', 'wsgi.py', 'asgi.py',
  'run.py', '__main__.py', 'Application.java', 'Main.java', 'Program.cs', 'config.ru',
  'index.php', 'App.swift', 'Application.kt', 'main.cpp', 'main.c'
]);

const fanOutValues = [...fanOut.values()].sort((a, b) => a - b);
const fanInValues = [...fanIn.values()].sort((a, b) => a - b);

function percentileThreshold(sortedArr, percentile) {
  if (sortedArr.length === 0) return 0;
  const idx = Math.floor(sortedArr.length * percentile);
  return sortedArr[Math.min(idx, sortedArr.length - 1)];
}

const fanOutTop10Threshold = percentileThreshold(fanOutValues, 0.9);
const fanInBottom25Threshold = percentileThreshold(fanInValues, 0.25);

function depthOfPath(filePath) {
  if (!filePath) return 99;
  const parts = filePath.split('/').filter(Boolean);
  return parts.length;
}

const entryScores = [];
nodes.forEach(n => {
  let score = 0;
  const fp = n.filePath || '';
  const base = path.basename(fp || n.name || '');

  if (n.type === 'document') {
    const isRoot = fp.split('/').filter(Boolean).length <= 1;
    if (base.toLowerCase() === 'readme.md' && isRoot) {
      score += 5;
    } else if (base.toLowerCase().endsWith('.md') && isRoot) {
      score += 2;
    }
  } else if (n.type === 'file' || n.type === 'config') {
    if (ENTRY_FILENAMES.has(base)) score += 3;
    const depth = depthOfPath(fp);
    if (depth <= 2) score += 1;
    if ((fanOut.get(n.id) || 0) >= fanOutTop10Threshold && (fanOut.get(n.id) || 0) > 0) score += 1;
    if ((fanIn.get(n.id) || 0) <= fanInBottom25Threshold) score += 1;
  }

  if (score > 0) {
    entryScores.push({ id: n.id, score, name: n.name, summary: n.summary || '' });
  }
});

entryScores.sort((a, b) => b.score - a.score);
const entryPointCandidates = entryScores.slice(0, 5);

// ---------- D: BFS from top code entry point ----------
// Skip documentation nodes for BFS start (no imports edges).
const codeEntry = entryScores.find(e => {
  const n = nodeById.get(e.id);
  return n && n.type !== 'document';
});

const bfsEdgeTypes = new Set(['imports', 'calls']);
const adjacency = new Map();
nodes.forEach(n => adjacency.set(n.id, []));
edges.forEach(e => {
  if (bfsEdgeTypes.has(e.type) && nodeById.has(e.source) && nodeById.has(e.target)) {
    adjacency.get(e.source).push(e.target);
  }
});

let bfsTraversal = { startNode: null, order: [], depthMap: {}, byDepth: {} };

if (codeEntry) {
  const startNode = codeEntry.id;
  const visited = new Set([startNode]);
  const order = [startNode];
  const depthMap = { [startNode]: 0 };
  const queue = [startNode];

  while (queue.length > 0) {
    const cur = queue.shift();
    const curDepth = depthMap[cur];
    const neighbors = adjacency.get(cur) || [];
    for (const next of neighbors) {
      if (!visited.has(next)) {
        visited.add(next);
        depthMap[next] = curDepth + 1;
        order.push(next);
        queue.push(next);
      }
    }
  }

  const byDepth = {};
  Object.entries(depthMap).forEach(([id, d]) => {
    const key = String(d);
    if (!byDepth[key]) byDepth[key] = [];
    byDepth[key].push(id);
  });

  bfsTraversal = { startNode, order, depthMap, byDepth };
}

// ---------- E: Non-code file inventory ----------
const nonCodeFiles = {
  documentation: [],
  infrastructure: [],
  data: [],
  config: []
};

nodes.forEach(n => {
  const entry = { id: n.id, name: n.name, type: n.type, summary: n.summary || '' };
  if (n.type === 'document') {
    nonCodeFiles.documentation.push(entry);
  } else if (n.type === 'service' || n.type === 'pipeline' || n.type === 'resource') {
    nonCodeFiles.infrastructure.push(entry);
  } else if (n.type === 'table' || n.type === 'schema' || n.type === 'endpoint') {
    nonCodeFiles.data.push(entry);
  } else if (n.type === 'config') {
    nonCodeFiles.config.push(entry);
  }
});

// ---------- F: Tightly coupled clusters ----------
const edgeKey = (a, b) => a + '=>' + b;
const edgeSet = new Set();
edges.forEach(e => {
  if (nodeById.has(e.source) && nodeById.has(e.target)) {
    edgeSet.add(edgeKey(e.source, e.target) + '|' + e.type);
  }
});

function hasEdge(a, b) {
  for (const e of edges) {
    if (e.source === a && e.target === b && (e.type === 'imports' || e.type === 'calls')) return true;
  }
  return false;
}

// find bidirectional pairs
const pairClusters = [];
const seenPairs = new Set();
nodes.forEach(a => {
  nodes.forEach(b => {
    if (a.id >= b.id) return;
    if (hasEdge(a.id, b.id) && hasEdge(b.id, a.id)) {
      const key = a.id + '|' + b.id;
      if (!seenPairs.has(key)) {
        seenPairs.add(key);
        pairClusters.push(new Set([a.id, b.id]));
      }
    }
  });
});

// Expand clusters: add nodes connecting to 2+ existing members (via any edge, directed either way)
function countConnections(nodeId, clusterSet) {
  let count = 0;
  edges.forEach(e => {
    if (e.source === nodeId && clusterSet.has(e.target)) count++;
    if (e.target === nodeId && clusterSet.has(e.source)) count++;
  });
  return count;
}

const expandedClusters = pairClusters.map(clusterSet => {
  let changed = true;
  while (changed && clusterSet.size < 5) {
    changed = false;
    for (const n of nodes) {
      if (clusterSet.has(n.id)) continue;
      const conns = countConnections(n.id, clusterSet);
      if (conns >= 2) {
        clusterSet.add(n.id);
        changed = true;
        if (clusterSet.size >= 5) break;
      }
    }
  }
  return clusterSet;
});

// Deduplicate clusters (subset merging) and compute edge counts
function clusterEdgeCount(clusterSet) {
  let count = 0;
  edges.forEach(e => {
    if (clusterSet.has(e.source) && clusterSet.has(e.target)) count++;
  });
  return count;
}

const uniqueClusters = [];
const seenSets = new Set();
expandedClusters.forEach(cs => {
  const key = [...cs].sort().join(',');
  if (!seenSets.has(key)) {
    seenSets.add(key);
    uniqueClusters.push({ nodes: [...cs], edgeCount: clusterEdgeCount(cs) });
  }
});

uniqueClusters.sort((a, b) => b.edgeCount - a.edgeCount);
const clusters = uniqueClusters.slice(0, 10);

// ---------- G: Layer list ----------
const layersOut = {
  count: layers.length,
  list: layers.map(l => ({ id: l.id, name: l.name, description: l.description }))
};

// ---------- H: Node summary index ----------
const nodeSummaryIndex = {};
nodes.forEach(n => {
  nodeSummaryIndex[n.id] = { name: n.name, type: n.type, summary: n.summary || '' };
});

const result = {
  scriptCompleted: true,
  entryPointCandidates,
  fanInRanking,
  fanOutRanking,
  bfsTraversal,
  nonCodeFiles,
  clusters,
  layers: layersOut,
  nodeSummaryIndex,
  totalNodes: nodes.length,
  totalEdges: edges.length
};

try {
  fs.writeFileSync(outputPath, JSON.stringify(result, null, 2));
} catch (e) {
  fail('Failed to write output file: ' + e.message);
}

process.exit(0);
