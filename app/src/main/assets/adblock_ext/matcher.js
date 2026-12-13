const LABEL_RE = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/;
const DIGITS_RE = /^[0-9]+$/;
const SCHEME_RE = /^[a-zA-Z][a-zA-Z0-9+.-]*$/;
const ALLOWED_SCHEMES = new Set(["http", "https", "ws", "wss"]);

function indexOfAuthorityEnd(input) {
  for (let i = 0; i < input.length; i += 1) {
    const ch = input[i];
    if (ch === "/" || ch === "?" || ch === "#") {
      return i;
    }
  }
  return -1;
}

function extractAuthorityToken(input) {
  const endIndex = indexOfAuthorityEnd(input);
  return endIndex >= 0 ? input.slice(0, endIndex) : input;
}

function stripAuthorityWithOptionalUserInfo(afterScheme) {
  const authority = extractAuthorityToken(afterScheme);
  const atIndex = authority.lastIndexOf("@");
  return atIndex >= 0 ? authority.slice(atIndex + 1) : authority;
}

function normalizeHostnameToken(rawHost) {
  let host = rawHost.trim().toLowerCase();
  if (!host) {
    return null;
  }

  const colonIndex = host.indexOf(":");
  if (colonIndex >= 0) {
    const port = host.slice(colonIndex + 1);
    if (!port || !DIGITS_RE.test(port)) {
      return null;
    }
    host = host.slice(0, colonIndex);
  }

  if (host.endsWith(".")) {
    host = host.slice(0, -1);
  }

  if (!host || host.length > 253) {
    return null;
  }

  const labels = host.split(".");
  if (labels.length < 2) {
    return null;
  }

  for (const label of labels) {
    if (label.length < 1 || label.length > 63 || !LABEL_RE.test(label)) {
      return null;
    }
  }

  if (labels.every((label) => DIGITS_RE.test(label))) {
    return null;
  }

  return host;
}

export function normalizeHost(rawHostOrUrl) {
  if (typeof rawHostOrUrl !== "string") {
    return null;
  }
  const trimmed = rawHostOrUrl.trim();
  if (!trimmed) {
    return null;
  }

  const schemeDelimiterIdx = trimmed.indexOf("://");
  const firstDelimiterIdx = indexOfAuthorityEnd(trimmed);

  let rawHostAndPort;
  if (
    schemeDelimiterIdx >= 0 &&
    (firstDelimiterIdx < 0 || schemeDelimiterIdx < firstDelimiterIdx)
  ) {
    const scheme = trimmed.slice(0, schemeDelimiterIdx);
    if (!SCHEME_RE.test(scheme)) {
      return null;
    }
    const schemeLower = scheme.toLowerCase();
    if (!ALLOWED_SCHEMES.has(schemeLower)) {
      return null;
    }
    rawHostAndPort = stripAuthorityWithOptionalUserInfo(
      trimmed.slice(schemeDelimiterIdx + 3)
    );
  } else if (trimmed.startsWith("//")) {
    rawHostAndPort = stripAuthorityWithOptionalUserInfo(trimmed.slice(2));
  } else {
    rawHostAndPort = extractAuthorityToken(trimmed);
  }

  if (!rawHostAndPort) {
    return null;
  }
  return normalizeHostnameToken(rawHostAndPort);
}

export function isHostBlocked(hostOrUrl, blockedSet, allowedSet) {
  const host = normalizeHost(hostOrUrl);
  if (!host) {
    return false;
  }

  const hasBlocked = blockedSet && typeof blockedSet.has === "function";
  const hasAllowed = allowedSet && typeof allowedSet.has === "function";

  let matchedBlock = false;
  let current = host;
  while (current) {
    if (hasAllowed && allowedSet.has(current)) {
      return false;
    }
    if (!matchedBlock && hasBlocked && blockedSet.has(current)) {
      matchedBlock = true;
    }
    const dotIndex = current.indexOf(".");
    if (dotIndex < 0 || dotIndex + 1 >= current.length) {
      break;
    }
    current = current.slice(dotIndex + 1);
  }

  return matchedBlock;
}

export class SyncTransaction {
  constructor() {
    this._reset();
  }

  _reset() {
    this._active = false;
    this._totalChunks = -1;
    this._corrupted = false;
    this._receivedIndices = new Set();
    this._blockedSet = new Set();
    this._allowedSet = new Set();
  }

  begin(totalChunks) {
    this._reset();
    if (!Number.isInteger(totalChunks) || totalChunks < 0) {
      return;
    }
    this._active = true;
    this._totalChunks = totalChunks;
  }

  addChunk(index, blockedLines = [], allowedLines = []) {
    if (!this._active || this._corrupted) {
      return false;
    }
    if (!Number.isInteger(index) || index < 0 || index >= this._totalChunks) {
      this._corrupted = true;
      return false;
    }
    this._receivedIndices.add(index);
    this._addLines(this._blockedSet, blockedLines);
    this._addLines(this._allowedSet, allowedLines);
    return true;
  }

  commit(expectedTotalChunks = undefined) {
    if (
      !this._active ||
      this._corrupted ||
      this._totalChunks < 0 ||
      this._receivedIndices.size !== this._totalChunks ||
      (expectedTotalChunks !== undefined && expectedTotalChunks !== this._totalChunks)
    ) {
      this._reset();
      return null;
    }
    const committed = {
      blockedSet: this._blockedSet,
      allowedSet: this._allowedSet,
    };
    this._reset();
    return committed;
  }

  _addLines(targetSet, lines) {
    if (Array.isArray(lines)) {
      for (const raw of lines) {
        if (typeof raw !== "string") continue;
        const domain = raw.trim().toLowerCase();
        if (domain) {
          targetSet.add(domain);
        }
      }
    } else if (typeof lines === "string") {
      for (const raw of lines.split(/\r?\n/)) {
        const domain = raw.trim().toLowerCase();
        if (domain) {
          targetSet.add(domain);
        }
      }
    }
  }
}
