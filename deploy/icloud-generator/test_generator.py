import http.client
import unittest
from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
from unittest.mock import patch

import generator


class GeneratorSecurityTest(unittest.TestCase):
    def test_host_is_derived_from_region_and_numeric_partition(self):
        self.assertEqual(generator.apple_host("global", "68"), "p68-maildomainws.icloud.com")
        self.assertEqual(generator.apple_host("china", "217"), "p217-maildomainws.icloud.com.cn")
        with self.assertRaises(generator.AppleError):
            generator.apple_host("global", "68.untrusted.test")
        with self.assertRaises(generator.AppleError):
            generator.apple_host("untrusted.test")

    def test_apple_redirect_is_not_followed(self):
        with patch.object(http.client, "HTTPSConnection") as connection:
            connection.return_value.getresponse.return_value.status = 302
            with self.assertRaises(generator.AppleError) as error:
                generator.operation("/generate", {"region": "global", "partition": "68", "cookie": "fixture=fake"})
            self.assertEqual(error.exception.code, "upstream_unavailable")
            connection.assert_called_once_with("p68-maildomainws.icloud.com", timeout=12, context=generator.TLS)
            connection.return_value.request.assert_called_once()
            self.assertTrue(generator.TLS.check_hostname)

    def test_cookie_header_injection_is_rejected_before_network(self):
        with patch.object(http.client, "HTTPSConnection") as connection:
            with self.assertRaises(generator.AppleError):
                generator.operation("/account", {"region": "global", "cookie": "fixture=fake\r\nX-Test: value"})
            connection.assert_not_called()

    def test_apple_rate_limit_formats_are_supported(self):
        for payload in ({"success": False, "error": -41015, "retryAfter": 120},
                        {"success": False, "error": {"errorCode": -41015, "retryAfter": 120}}):
            with self.subTest(payload=payload), self.assertRaises(generator.AppleError) as error:
                generator.hme_result(payload)
            self.assertEqual(error.exception.code, "rate_limited")
            self.assertEqual(error.exception.retry_after, 120)

    def test_retry_after_supports_seconds_and_http_date(self):
        future = datetime.now(timezone.utc) + timedelta(minutes=5)
        self.assertEqual(generator.retry_after_seconds(" 42 "), 42)
        self.assertIsNone(generator.retry_after_seconds("unknown"))
        wait = generator.retry_after_seconds(format_datetime(future, usegmt=True))
        self.assertGreater(wait, 290)
        self.assertLessEqual(wait, 300)

    def test_account_prefers_the_apple_service_hostname_over_user_partition(self):
        account = {
            "dsInfo": {"dsid": "123", "isHideMyEmailFeatureAvailable": True},
            "userPartition": "206",
            "webservices": {"maildomainws": {"url": "https://p217-maildomainws.icloud.com.cn"}},
        }
        with patch.object(generator, "apple_request", return_value=account), \
                patch.object(generator, "list_addresses", return_value=[]) as entries:
            self.assertEqual(generator.account("china", "fixture=fake"), {"identity": "123", "partition": "217"})
            entries.assert_called_once_with("china", "217", "fixture=fake")
            with self.assertRaises(generator.AppleError) as error:
                generator.account("global", "fixture=fake")
            self.assertEqual(error.exception.code, "region_mismatch")

    def test_valid_web_session_does_not_hide_an_unreachable_mail_domain(self):
        account = {"dsInfo": {"dsid": "123", "isHideMyEmailFeatureAvailable": True}, "userPartition": "206"}
        with patch.object(generator, "apple_request", return_value=account), \
                patch.object(generator, "list_addresses", side_effect=generator.AppleError("upstream_unavailable")):
            with self.assertRaises(generator.AppleError) as error:
                generator.account("global", "fixture=fake")
            self.assertEqual(error.exception.code, "maildomain_unavailable")

    def test_directory_preserves_inactive_state_and_address_identifier(self):
        entry = {"anonymousId": "sample_id", "hme": "sample@icloud.com", "isActive": False, "label": "旧地址",
                 "forwardToEmail": "forward@example.test", "createTimestamp": 1796651656036}
        self.assertEqual(generator.directory_entry(entry), {
            "id": "sample_id", "address": "sample@icloud.com", "state": "inactive", "label": "旧地址", "note": "",
            "forwardTo": "forward@example.test", "createdAt": 1796651656036,
        })
        with self.assertRaises(generator.AppleError):
            generator.directory_entry({**entry, "isActive": "false"})

    def test_address_changes_send_only_validated_identifier(self):
        data = {"region": "china", "partition": "217", "cookie": "fixture=fake", "identity": "123", "anonymousId": "sample_id"}
        for action in ("/deactivate", "/delete"):
            with self.subTest(action=action), patch.object(generator, "apple_request", return_value={"success": True}) as request:
                self.assertEqual(generator.operation(action, data), {"changed": True})
                request.assert_called_once_with("china", "fixture=fake", "POST", "/v1/hme" + action + generator.WEB_QUERY + "123",
                                                partition="217", payload={"anonymousId": "sample_id"})
        with patch.object(generator, "apple_request") as request, self.assertRaises(generator.AppleError):
            generator.operation("/delete", {**data, "identity": "123&other=1"})
            request.assert_not_called()


if __name__ == "__main__":
    unittest.main()
