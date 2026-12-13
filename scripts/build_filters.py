from __future__ import annotations

import argparse
import gzip
import json
import re
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

ADGUARD_DNS_URL = "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"
ABPINDO_URL = "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt"
DEFAULT_SOURCE_LABEL = "Bawaan (AdGuard DNS + ABPindo)"

_ALLOW_RULE_RE = re.compile(r"^@@\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$")
_BLOCK_RULE_RE = re.compile(r"^\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$")
_LABEL_RE = re.compile(r"^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$")

# Only unconditional network modifiers safe for domain-level subresource matching are accepted.
# Negating/scoped/cosmetic/DNS-rewrite modifiers (badfilter, domain=, denyallow=, dnsrewrite=,
# dnstype=, ctag=, app=, csp=, redirect=, redirect-rule=, rewrite=, removeparam=, header=,
# replace=, elemhide, generichide, specifichide, document, popup, popunder, all, ~third-party,
# resource-type scopes) are ignored rather than turned into global domain block/allow rules.
_ALLOWED_GLOBAL_MODIFIERS = frozenset({"third-party", "3p", "important", "match-case"})


def _has_supported_modifiers(raw_modifiers: str | None) -> bool:
    if raw_modifiers is None:
        return True
    spec = raw_modifiers[1:].strip() if raw_modifiers.startswith("$") else raw_modifiers.strip()
    if not spec:
        return False
    tokens = [part.strip().lower() for part in spec.split(",")]
    return all(token in _ALLOWED_GLOBAL_MODIFIERS for token in tokens)


def normalize_host(raw_host: str) -> str | None:
    host = raw_host.strip().lower()
    if ":" in host:
        host, _, port = host.partition(":")
        if not port.isdigit():
            return None
    host = host.rstrip(".")
    if not host or len(host) > 253 or "." not in host:
        return None
    labels = host.split(".")
    if any(not _LABEL_RE.match(label) for label in labels):
        return None
    return host


def parse_filter_lines(lines: Iterable[str]) -> tuple[set[str], set[str]]:
    blocked: set[str] = set()
    allowed: set[str] = set()

    for raw_line in lines:
        line = raw_line.strip()
        if not line or line.startswith("!") or line.startswith("#") or line.startswith("["):
            continue

        allow_match = _ALLOW_RULE_RE.match(line)
        if allow_match:
            if not _has_supported_modifiers(allow_match.group(2)):
                continue
            host = normalize_host(allow_match.group(1))
            if host:
                allowed.add(host)
            continue

        block_match = _BLOCK_RULE_RE.match(line)
        if block_match:
            if not _has_supported_modifiers(block_match.group(2)):
                continue
            host = normalize_host(block_match.group(1))
            if host:
                blocked.add(host)

    return blocked, allowed


def compile_filters(
    sources: list[tuple[str, str]],
    output_dir: Path,
    updated_at_iso: str | None = None,
    source_label: str = DEFAULT_SOURCE_LABEL,
) -> dict:
    output_dir.mkdir(parents=True, exist_ok=True)

    merged_blocked: set[str] = set()
    merged_allowed: set[str] = set()
    for _, content in sources:
        blocked, allowed = parse_filter_lines(content.splitlines())
        merged_blocked.update(blocked)
        merged_allowed.update(allowed)

    merged_blocked.difference_update(merged_allowed)

    sorted_blocked = sorted(merged_blocked)
    sorted_allowed = sorted(merged_allowed)

    blocked_payload = ("\n".join(sorted_blocked) + ("\n" if sorted_blocked else "")).encode("utf-8")
    allowed_payload = "\n".join(sorted_allowed) + ("\n" if sorted_allowed else "")

    (output_dir / "filters.txt.gz").write_bytes(gzip.compress(blocked_payload, compresslevel=9, mtime=0))
    (output_dir / "allowlist.txt").write_text(allowed_payload, encoding="utf-8")

    timestamp = updated_at_iso or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    meta = {
        "domainCount": len(sorted_blocked),
        "allowCount": len(sorted_allowed),
        "updatedAtIso": timestamp,
        "sourceLabel": source_label,
    }
    (output_dir / "filter_meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    return meta


def download_text(url: str, timeout_seconds: int = 60) -> str:
    request = urllib.request.Request(
        url,
        headers={"User-Agent": "PrivaGecko-FilterCompiler/1.0"},
    )
    with urllib.request.urlopen(request, timeout=timeout_seconds) as response:
        return response.read().decode("utf-8", errors="replace")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compile AdGuard DNS Filter + ABPindo assets for PrivaGecko.")
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("app/src/main/assets/adblock_ext"),
        help="Output directory for compiled filter assets.",
    )
    args = parser.parse_args(argv)

    sources = [
        ("AdGuard DNS Filter", download_text(ADGUARD_DNS_URL)),
        ("ABPindo", download_text(ABPINDO_URL)),
    ]
    meta = compile_filters(sources, args.output)
    if meta["domainCount"] < 1000:
        raise SystemExit(f"Compiled domain count unexpectedly low: {meta['domainCount']}")

    print(
        f"Compiled {meta['domainCount']} blocked domains and {meta['allowCount']} allowlist domains "
        f"to {args.output} ({meta['updatedAtIso']})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
