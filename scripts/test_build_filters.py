import gzip
import json
import tempfile
import unittest
from pathlib import Path

from scripts.build_filters import compile_filters, parse_filter_lines


class BuildFiltersTest(unittest.TestCase):
    def test_parses_block_allow_and_strips_modifiers_comments(self):
        lines = [
            "! Title: Sample",
            "[Adblock Plus 2.0]",
            "# comment",
            "||ADS.Example.COM^$third-party",
            "@@||Ok.Example.com^$important",
            "||bad/path/only^",
            "||*.wildcard.com^",
            "||localhost^",
            "||trailing.dot.net.^",
            "||duplicate.net^",
            "||duplicate.net^",
            "##.ad-banner",
        ]
        blocked, allowed = parse_filter_lines(lines)
        self.assertEqual(blocked, {"ads.example.com", "trailing.dot.net", "duplicate.net"})
        self.assertEqual(allowed, {"ok.example.com"})

    def test_ignores_badfilter_scoped_and_cosmetic_modifiers_while_keeping_global_modifiers(self):
        lines = [
            "||global3p.com^$3p",
            "||case.net^$match-case,important",
            "||pl.ua^$badfilter",
            "||pages.dev^$script,domain=example.co.id",
            "||admarketplace.net^$popup,third-party",
            "||lockerimage.com^$all",
            "||dns-rewrite.example^$dnsrewrite=1.2.3.4",
            "||deny-allow.example^$denyallow=ok.deny-allow.example",
            "@@||exoclick.com^$domain=pemersatufun.site",
            "@@||magsrv.com^$domain=pemersatufun.site",
            "@@||poweredby.jads.co^$script,subdocument,domain=video.pemersatu.org",
            "@@||digitalponsel.com^$elemhide",
            "@@||novelgo.id^$generichide",
            "@@||ads.id^$~third-party",
            "@@||global-allow.example^$important,3p",
        ]
        blocked, allowed = parse_filter_lines(lines)
        self.assertEqual(blocked, {"global3p.com", "case.net"})
        self.assertEqual(allowed, {"global-allow.example"})

    def test_compile_filters_merges_dedups_and_writes_gzip_and_meta(self):
        sources = [
            ("AdGuard", "||a.com^\n||b.com^\n||exoclick.com^\n||magsrv.com^\n@@||good.com^\n"),
            (
                "ABPindo",
                "||b.com^\n||c.id^\n||good.com^\n"
                "@@||exoclick.com^$domain=pemersatufun.site\n"
                "@@||magsrv.com^$domain=pemersatufun.site\n"
                "@@||poweredby.jads.co^$script,subdocument,domain=video.pemersatu.org\n"
                "@@||novelgo.id^$generichide\n",
            ),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            meta = compile_filters(sources, Path(tmp), updated_at_iso="2026-12-13T00:00:00Z")
            self.assertEqual(meta["domainCount"], 5)
            self.assertEqual(meta["allowCount"], 1)
            self.assertEqual(meta["sourceLabel"], "Bawaan (AdGuard DNS + ABPindo)")
            domains = gzip.decompress((Path(tmp) / "filters.txt.gz").read_bytes()).decode("utf-8").splitlines()
            self.assertEqual(domains, ["a.com", "b.com", "c.id", "exoclick.com", "magsrv.com"])
            allow = (Path(tmp) / "allowlist.txt").read_text(encoding="utf-8").splitlines()
            self.assertEqual(allow, ["good.com"])
            self.assertEqual(set(domains) & set(allow), set())
            saved_meta = json.loads((Path(tmp) / "filter_meta.json").read_text(encoding="utf-8"))
            self.assertEqual(saved_meta["updatedAtIso"], "2026-12-13T00:00:00Z")
            self.assertEqual(saved_meta["domainCount"], 5)
            self.assertEqual(saved_meta["allowCount"], 1)


if __name__ == "__main__":
    unittest.main()
