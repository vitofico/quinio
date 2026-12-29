"""Which migration branches the script directory holds.

Shared by ``/readyz`` and ``scripts/migrate.py``, so the server never calls
itself behind after a migration that did everything it should.
"""

from __future__ import annotations


def _declared_labels(rev) -> tuple[str, ...]:
    """Labels DECLARED on this revision (not propagated from descendants).

    `rev.branch_labels` (public) propagates labels backward to every ancestor,
    which makes it useless for "where is the label declared?". `_orig_branch_labels`
    is the canonical declared-labels storage and has been stable across
    Alembic 1.x.
    """
    return tuple(getattr(rev, "_orig_branch_labels", ()) or ())


def existing_branch_labels(script) -> set[str]:
    """Set of all branch labels declared anywhere in the script directory."""
    labels: set[str] = set()
    for rev in script.walk_revisions():
        labels.update(_declared_labels(rev))
    return labels


def backbone_head(script) -> str:
    """Return the last revision on the unlabeled linear backbone.

    Walks oldest→newest until the first revision that DECLARES a branch_label;
    returns the prior revision. We do NOT take a `get_heads()` shortcut
    because it would return a branch head (e.g. 'ai_001') once any branch
    exists, which is not the backbone tip.
    """
    backbone_tip: str | None = None
    # walk_revisions() is newest-to-oldest; reverse for oldest-to-newest.
    for rev in reversed(list(script.walk_revisions())):
        if _declared_labels(rev):
            break
        backbone_tip = rev.revision
    if backbone_tip is None:
        raise RuntimeError("no unlabeled backbone found in script directory")
    return backbone_tip
