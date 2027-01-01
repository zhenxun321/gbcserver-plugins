#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const rootDir = path.resolve(__dirname, '..');
const webDir = path.join(rootDir, 'core', 'src', 'main', 'resources', 'web');
const hasCJK = /[\u4e00-\u9fff]/;

function loadDict(filePath, globalKey) {
  const code = fs.readFileSync(filePath, 'utf8');
  const sandbox = { window: {} };
  vm.runInNewContext(code, sandbox);
  return sandbox.window[globalKey] || {};
}

const playerDict = loadDict(path.join(webDir, 'i18n-player.js'), 'GBC_TRANSLATIONS_PLAYER');
const adminDict = loadDict(path.join(webDir, 'i18n-admin.js'), 'GBC_TRANSLATIONS_ADMIN');
const allDict = Object.assign({}, playerDict, adminDict);

function buildTemplateMatchers(dict) {
  const matchers = [];
  for (const key of Object.keys(dict)) {
    if (!key.includes('${') && !/%[ds]/.test(key)) continue;
    const parts = key.split(/(\$\{[^}]+\}|%[ds])/g);
    const regexStr =
      '^' +
      parts
        .map((part) =>
          part.startsWith('${') || /^%[ds]$/.test(part)
            ? '([\\s\\S]*?)'
            : part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'),
        )
        .join('') +
      '$';
    matchers.push(new RegExp(regexStr));
  }
  return matchers;
}

const playerMatchers = buildTemplateMatchers(playerDict);
const allMatchers = buildTemplateMatchers(allDict);

function isCovered(text, dict, matchers) {
  const trimmed = text.replace(/\s+/g, ' ').trim();
  if (!trimmed || !hasCJK.test(trimmed)) return true;
  if (Object.prototype.hasOwnProperty.call(dict, trimmed)) return true;
  const rawTrimmed = text.trim();
  if (Object.prototype.hasOwnProperty.call(dict, rawTrimmed)) return true;
  for (const re of matchers) {
    const m = trimmed.match(re) || rawTrimmed.match(re);
    if (m) {
      const captures = m.slice(1);
      if (captures.every((c) => !hasCJK.test(c))) {
        return true;
      }
    }
  }
  return false;
}

function extractHtmlStrings(html) {
  const results = new Set();
  const cleaned = html
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '')
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, '')
    .replace(/<code\b[^>]*>[\s\S]*?<\/code>/gi, '<code/>')
    .replace(/<pre\b[^>]*>[\s\S]*?<\/pre>/gi, '<pre/>');

  const textRe = />([^<]+)</g;
  let m;
  while ((m = textRe.exec(cleaned)) !== null) {
    const val = m[1].replace(/\s+/g, ' ').trim();
    if (hasCJK.test(val)) results.add(val);
  }

  const attrRe = /\b(?:placeholder|title|aria-label|alt)\s*=\s*(?:"([^"]*)"|'([^']*)')/gi;
  while ((m = attrRe.exec(cleaned)) !== null) {
    const val = (m[1] !== undefined ? m[1] : m[2]).trim();
    if (hasCJK.test(val)) results.add(val);
  }
  return [...results];
}

function extractInlineScripts(html) {
  const scripts = [];
  const re = /<script\b(?![^>]*\bsrc=)[^>]*>([\s\S]*?)<\/script>/gi;
  let m;
  while ((m = re.exec(html)) !== null) {
    scripts.push(m[1]);
  }
  return scripts.join('\n');
}

function extractJsStrings(code) {
  const results = new Set();
  let i = 0;
  const n = code.length;
  while (i < n) {
    const ch = code[i];
    const next = code[i + 1];
    if (ch === '/' && next === '/') {
      i += 2;
      while (i < n && code[i] !== '\n') i++;
      continue;
    }
    if (ch === '/' && next === '*') {
      i += 2;
      while (i < n && !(code[i] === '*' && code[i + 1] === '/')) i++;
      i += 2;
      continue;
    }
    if (ch === '/' && next !== '/' && next !== '*') {
      let prevIdx = i - 1;
      while (prevIdx >= 0 && /\s/.test(code[prevIdx])) prevIdx--;
      const prevCh = prevIdx >= 0 ? code[prevIdx] : '';
      if (!prevCh || '=(,:!?[{;&|+-*%^~<>'.includes(prevCh)) {
        i++;
        let inClass = false;
        while (i < n && code[i] !== '\n') {
          if (code[i] === '\\') {
            i += 2;
            continue;
          }
          if (code[i] === '[') inClass = true;
          else if (code[i] === ']') inClass = false;
          else if (code[i] === '/' && !inClass) {
            i++;
            while (i < n && /[a-z]/i.test(code[i])) i++;
            break;
          }
          i++;
        }
        continue;
      }
    }
    if (ch === "'" || ch === '"') {
      const quote = ch;
      let str = '';
      i++;
      while (i < n && code[i] !== quote) {
        if (code[i] === '\\' && i + 1 < n) {
          const esc = code[i + 1];
          if (esc === 'n') str += '\n';
          else if (esc === 't') str += '\t';
          else str += esc;
          i += 2;
        } else {
          str += code[i++];
        }
      }
      i++;
      const trimmed = str.trim();
      if (hasCJK.test(trimmed)) {
        if (trimmed.includes('<') && trimmed.includes('>')) {
          for (const inner of extractHtmlStrings(trimmed)) {
            results.add(inner);
          }
        } else {
          results.add(trimmed);
        }
      }
      continue;
    }
    if (ch === '`') {
      i++;
      const readTemplate = () => {
        let buf = '';
        while (i < n) {
          if (code[i] === '\\' && i + 1 < n) {
            const esc = code[i + 1];
            if (esc === 'n') buf += '\n';
            else if (esc === 't') buf += '\t';
            else buf += esc;
            i += 2;
            continue;
          }
          if (code[i] === '$' && code[i + 1] === '{') {
            buf += '${';
            i += 2;
            let braceDepth = 1;
            let exprBuf = '';
            while (i < n && braceDepth > 0) {
              const c = code[i];
              if (c === "'" || c === '"') {
                const q = c;
                let inner = '';
                exprBuf += c;
                i++;
                while (i < n && code[i] !== q) {
                  if (code[i] === '\\' && i + 1 < n) {
                    inner += code[i + 1];
                    exprBuf += code[i] + code[i + 1];
                    i += 2;
                  } else {
                    inner += code[i];
                    exprBuf += code[i++];
                  }
                }
                if (i < n) exprBuf += code[i++];
                if (hasCJK.test(inner.trim())) results.add(inner.trim());
                continue;
              }
              if (c === '`') {
                i++;
                const nested = readTemplate();
                if (hasCJK.test(nested.trim())) results.add(nested.trim());
                exprBuf += '`' + nested + '`';
                continue;
              }
              if (c === '{') braceDepth++;
              else if (c === '}') {
                braceDepth--;
                if (braceDepth === 0) {
                  i++;
                  break;
                }
              }
              exprBuf += code[i++];
            }
            buf += exprBuf + '}';
            continue;
          }
          if (code[i] === '`') {
            i++;
            break;
          }
          buf += code[i++];
        }
        return buf;
      };
      const str = readTemplate();
      const trimmed = str.trim();
      if (hasCJK.test(trimmed)) {
        if (trimmed.includes('<') && trimmed.includes('>')) {
          for (const inner of extractHtmlStrings(trimmed)) {
            results.add(inner);
          }
        } else {
          results.add(trimmed);
        }
      }
      continue;
    }
    i++;
  }
  return [...results];
}

// Runtime concatenated fragments that are covered as full template keys in dictionaries
const coveredConcatFragments = new Set([
  '小时',
  '分钟',
  '模式:',
  '- 玩家门户',
  '在线',
  '当前在线玩家:',
  '天',
  '上次签到:',
  '白名单授权有效至',
  '库存',
  '- 管理端',
  '管理员:',
  '第',
  '页（共',
  '条）',
  '为玩家「',
  '」设置新密码（6-72字节）：',
  '已生成兑换码:',
  '确认删除兑换码「',
  '」吗？此操作不可撤销。',
  '确认删除玩家「',
  '」及其签到/积分记录吗？此操作不可撤销。',
  '服务端返回了非 JSON 响应 (HTTP',
  '${it.points} 积分 · ${it.stock == null ? \'无限库存\' : (\'库存 \' + it.stock)}',
]);

const ignoredExact = new Set([
  '中文',
  '简体中文',
  '切换到简体中文',
]);

const targets = [
  { file: 'index.html', scope: 'player', type: 'html' },
  { file: 'player.js', scope: 'player', type: 'js' },
  { file: 'theme.js', scope: 'player', type: 'js' },
  { file: 'interaction-effects.js', scope: 'player', type: 'js' },
  { file: 'admin.html', scope: 'admin', type: 'html' },
  { file: 'admin.js', scope: 'admin', type: 'js' },
];

let totalMissing = 0;
for (const target of targets) {
  const fullPath = path.join(webDir, target.file);
  if (!fs.existsSync(fullPath)) continue;
  const content = fs.readFileSync(fullPath, 'utf8');
  const htmlStrings = target.type === 'html' ? extractHtmlStrings(content) : [];
  const jsStrings = target.type === 'html'
    ? extractJsStrings(extractInlineScripts(content))
    : extractJsStrings(content);
  const extracted = [...new Set([...htmlStrings, ...jsStrings])];
  const dict = target.scope === 'player' ? playerDict : allDict;
  const matchers = target.scope === 'player' ? playerMatchers : allMatchers;

  const missing = extracted.filter((s) => {
    if (ignoredExact.has(s) || coveredConcatFragments.has(s)) return false;
    // Pure ${expr} interpolation: inner string literals are already extracted and checked individually
    if (/^\$\{[\s\S]*\}$/.test(s)) return false;
    return !isCovered(s, dict, matchers);
  });

  if (missing.length > 0) {
    totalMissing += missing.length;
    console.log(`\n=== ${target.file} (${target.scope}) — ${missing.length} missing ===`);
    for (const item of missing) {
      console.log('  ' + JSON.stringify(item));
    }
  }
}

console.log(`\nTotal missing i18n strings: ${totalMissing}`);
if (totalMissing > 0) process.exit(1);

// Runtime smoke check for i18n.js engine & template interpolation
const runtimeSandbox = {
  window: {
    confirm: (m) => m,
    alert: (m) => m,
    prompt: (m) => m,
    addEventListener: () => {},
  },
  document: {
    title: 'GBC 玩家门户',
    readyState: 'loading',
    documentElement: { lang: 'zh-CN' },
    addEventListener: () => {},
    dispatchEvent: () => {},
    querySelectorAll: () => [],
  },
  navigator: { language: 'en-US' },
  localStorage: { getItem: () => null, setItem: () => {} },
  CustomEvent: function (name, opts) {
    this.name = name;
    this.detail = opts && opts.detail;
  },
};
runtimeSandbox.window.window = runtimeSandbox.window;
for (const f of ['i18n-player.js', 'i18n-admin.js', 'i18n.js']) {
  vm.runInNewContext(fs.readFileSync(path.join(webDir, f), 'utf8'), runtimeSandbox);
}
const translate = runtimeSandbox.window.GBCI18N.t;
const smokeCases = [
  '在线 3 / 20',
  '模式: 网页授权白名单',
  '100 积分 · 库存 5',
  '100 积分 · 无限库存',
  '第 2 / 5 页（共 210 条）',
  '为玩家「Steve」设置新密码（6-72字节）：',
  '确认删除兑换码「VIP2026」吗？此操作不可撤销。',
  '签到成功！获得 14 积分（连续 3 天）',
  '积分不足（需要 50，当前 10）。',
  'GBC Server - 管理端',
];
for (const sample of smokeCases) {
  const translated = translate(sample);
  if (hasCJK.test(translated)) {
    console.error(`Runtime translation smoke check failed: ${sample} => ${translated}`);
    process.exit(1);
  }
}
console.log(`Runtime i18n smoke check passed (${smokeCases.length} cases).`);
process.exit(0);
