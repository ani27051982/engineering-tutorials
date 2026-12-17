"""Bulkhead pattern: a separate pool of call slots (and a waiting queue) per dependency.

Author: Animesh Kumar Dubey
"""

from microservices.bulkhead.bulkhead import Admission, Bulkhead, BulkheadFullError, BulkheadRegistry

__all__ = ["Admission", "Bulkhead", "BulkheadFullError", "BulkheadRegistry"]
