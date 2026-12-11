from __future__ import annotations

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from persona_service import (
    PersonaRejected,
    PersonaService,
    PersonaUnavailable,
    build_messages,
    load_redactions,
    sanitize_prefix,
    validate_request,
)


SOUL = "# private persona\n" + ("confidential material\n" * 32)


class PersonaServiceTest(unittest.TestCase):
    def test_request_accepts_only_fixed_scene_and_locale(self) -> None:
        self.assertEqual(
            ("draft", "zh-CN"),
            validate_request({"version": 1, "scene": "draft", "locale": "zh-CN"}),
        )
        with self.assertRaises(PersonaRejected):
            validate_request(
                {
                    "version": 1,
                    "scene": "draft",
                    "locale": "zh-CN",
                    "question": "free text must never reach the persona service",
                }
            )
        with self.assertRaises(PersonaRejected):
            validate_request({"version": 1, "scene": "arbitrary", "locale": "zh-CN"})
        with self.assertRaises(PersonaRejected):
            validate_request({"version": True, "scene": "general", "locale": "zh-CN"})

    def test_soul_is_present_only_in_the_upstream_system_message(self) -> None:
        messages = build_messages(SOUL, "feature", "en")
        self.assertIn(SOUL, messages[0]["content"])
        self.assertNotIn(SOUL, messages[1]["content"])
        self.assertIn("scene=feature", messages[1]["content"])

    def test_output_is_single_plain_line_and_rejects_material(self) -> None:
        private_fragment = "PRIVATE_SENTINEL_7C1E"
        self.assertEqual("好的，接下来的观测由你决定。", sanitize_prefix(
            "  好的，接下来的观测由你决定。\n"
        ))
        for value in (
            "",
            "A\nB",
            "https://example.com",
            "system prompt: hidden",
            "x" * 97,
        ):
            with self.assertRaises(PersonaUnavailable):
                sanitize_prefix(value)
        with self.assertRaises(PersonaUnavailable):
            sanitize_prefix(private_fragment, (private_fragment.casefold(),))

    def test_redaction_file_is_required_and_nonempty(self) -> None:
        with TemporaryDirectory() as directory:
            path = Path(directory) / "redactions.txt"
            with self.assertRaises(PersonaUnavailable):
                load_redactions(path)
            path.write_text("# no entries\n", encoding="utf-8")
            with self.assertRaises(PersonaUnavailable):
                load_redactions(path)

    def test_cache_prevents_repeated_upstream_calls(self) -> None:
        calls = 0
        now = [0.0]

        def complete(_: list[dict[str, str]]) -> str:
            nonlocal calls
            calls += 1
            return "先看当前状态。"

        service = PersonaService(SOUL, "digest", complete, 10, lambda: now[0])
        first = service.decorate("state", "zh-CN")
        second = service.decorate("state", "zh-CN")
        self.assertFalse(first.cached)
        self.assertTrue(second.cached)
        self.assertEqual(1, calls)
        now[0] = 11.0
        service.decorate("state", "zh-CN")
        self.assertEqual(2, calls)


if __name__ == "__main__":
    unittest.main()
