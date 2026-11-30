    @property
    def _client(self) -> Any:
        entry = self.key_pool.get_active_entry()
        if entry:
            return self.key_pool.get_client_for_entry(entry)
        return None

    def set_test_client(self, client: Any) -> None:
        """Test-only client injection; keeps the read-only API property unchanged."""
        self._test_client = client
