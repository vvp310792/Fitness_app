"""Public errors contain no upstream exceptions or sensitive request content."""
class ServiceError(Exception):
    def __init__(self, status, code, message, retry_after=None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message
        self.retry_after = retry_after
