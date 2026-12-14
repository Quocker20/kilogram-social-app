"""Single source of truth for implicit-feedback weights (SQL side)."""
from sqlalchemy import case

import models

WEIGHTS = {"COMMENT": 5, "LIKE": 3, "UNLIKE": -3, "DELETE_COMMENT": -5}


def score_case():
    """CASE interaction_type WHEN ... THEN weight ... ELSE 0 END (portable SQL)."""
    col = models.UserInteraction.interaction_type
    return case(*[(col == k, v) for k, v in WEIGHTS.items()], else_=0)
