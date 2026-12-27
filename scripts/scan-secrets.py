#!/usr/bin/env python3
"""扫描仓库源码/配置中的疑似密钥，确保决赛 ZIP 密钥扫描零命中。

用法：
    python scripts/scan-secrets.py

扫描对象为 `git ls-files` 列出的已跟踪文件（自动排除 .env、node_modules、
dist、target、.venv、models 等被忽略内容）。发现疑似密钥时返回非 0。
"""

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# 只匹配真实密钥特征，避免误报占位符、短测试串与 ${VAR:-default} 注入。
PATTERNS = [
    (re.compile(r'sk-[A-Za-z0-9]{20,}'), 'OpenAI/DeepSeek 风格 API 密钥'),
    (re.compile(r'AKIA[0-9A-Z]{16}'), 'AWS Access Key'),
    (re.compile(r'gh[pousr]_[A-Za-z0-9]{36,}'), 'GitHub Token'),
    (re.compile(r'-----BEGIN [A-Z ]*PRIVATE KEY-----'), '私钥(PEM)'),
    (
        re.compile(
            r'(?i)\b(api[_-]?key|secret|password|passwd|token)\b\s*[:=]\s*'
            r'["\']?[A-Za-z0-9_\-+/]{32,}["\']?'
        ),
        '高熵密钥赋值',
    ),
]

TEXT_SUFFIXES = {
    '.java', '.py', '.js', '.ts', '.vue', '.yml', '.yaml', '.json',
    '.xml', '.properties', '.md', '.txt', '.sql', '.ps1', '.bat', '.sh',
    '.env', '.example', '.html', '.css', '.gradle', '.kt',
}


def tracked_files():
    try:
        out = subprocess.run(
            ['git', 'ls-files'], cwd=ROOT, check=True,
            capture_output=True, text=True,
        )
        return [ROOT / line for line in out.stdout.splitlines() if line.strip()]
    except Exception:
        return None


def candidates():
    tracked = tracked_files()
    if tracked is not None:
        return tracked
    return [
        p for p in ROOT.rglob('*')
        if p.is_file()
        and not any(part in {'node_modules', 'dist', 'target', '.venv', 'venv',
                             'models', '.git', '__pycache__', 'logs'} for part in p.parts)
    ]


def scan():
    hits = []
    for path in candidates():
        if path.suffix not in TEXT_SUFFIXES:
            continue
        try:
            text = path.read_text(encoding='utf-8', errors='ignore')
        except OSError:
            continue
        for lineno, line in enumerate(text.splitlines(), 1):
            for pattern, label in PATTERNS:
                if pattern.search(line):
                    hits.append((path, lineno, label, line.strip()[:100]))
                    break
    return hits


def main():
    hits = scan()
    if hits:
        print(f'发现 {len(hits)} 处疑似密钥：')
        for path, lineno, label, sample in hits:
            print(f'  {path.relative_to(ROOT)}:{lineno} [{label}] {sample}')
        sys.exit(1)
    print('密钥扫描通过：0 命中。')
    sys.exit(0)


if __name__ == '__main__':
    main()