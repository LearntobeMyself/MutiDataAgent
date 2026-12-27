import unittest

from app.api_token import allows_anonymous


class ApiTokenTest(unittest.TestCase):
    def test_empty_token_stays_anonymous(self):
        self.assertTrue(allows_anonymous("POST", "/documents/parse", "/documents/parse", ""))

    def test_health_and_preflight_stay_open(self):
        self.assertTrue(allows_anonymous("GET", "/health", "/health", "demo-token"))
        self.assertTrue(allows_anonymous("OPTIONS", "/documents/parse", "/documents/parse", "demo-token"))
        self.assertTrue(allows_anonymous("GET", "/%68ealth", "/%68ealth", "demo-token"))

    def test_encoded_parse_and_embedding_need_the_token(self):
        self.assertFalse(allows_anonymous("POST", "/%64ocuments/parse", "/%64ocuments/parse", "demo-token"))
        self.assertFalse(allows_anonymous("POST", "/embeddings", "/embeddings", "demo-token"))
        self.assertFalse(allows_anonymous("POST", "/api/embedding", "/api/embedding", "demo-token"))
        self.assertFalse(allows_anonymous("POST", "/docs/../documents/parse", "/docs/../documents/parse", "demo-token"))

    def test_bad_encoding_is_denied(self):
        self.assertFalse(allows_anonymous("POST", "/documents/%zz", "/documents/%zz", "demo-token"))


if __name__ == "__main__":
    unittest.main()
