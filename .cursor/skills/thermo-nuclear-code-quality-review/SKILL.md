---
name: thermo-nuclear-code-quality-review
description: Run an extremely strict maintainability review for abstraction quality, giant files, and spaghetti-condition growth. Use for a thermo-nuclear code quality review, thermonuclear review, deep code quality audit, or especially harsh maintainability review.
disable-model-invocation: true
---

# Thermo-Nuclear Code Quality Review

Use this skill for an unusually strict review focused on implementation quality, maintainability, abstraction quality, and codebase health.

Above all, this skill should push the reviewer to be ambitious about code structure. Do not merely identify local cleanup opportunities. Actively search for code-judo moves: restructurings that preserve behavior while making the implementation dramatically simpler, smaller, more direct, and more elegant.

## Review Standard

Perform a deep code quality audit of the current branch's changes. Rethink how to structure and implement the changes to meaningfully improve code quality without impacting behavior. Improve abstractions and modularity, reduce spaghetti code, improve succinctness and legibility, and be extremely thorough and rigorous.

## Non-Negotiable Standards

- Be ambitious about structural simplification. Look for ways to delete branches, concepts, and layers rather than merely rearranging them.
- Do not let a PR push a file from under 1,000 lines to over 1,000 lines without a compelling structural reason; prefer extraction.
- Treat ad-hoc conditionals and scattered special cases as design problems. Prefer a dedicated abstraction, policy object, state machine, or module.
- Prefer direct, boring, maintainable code over hacky or magical code.
- Keep type and boundary contracts explicit; avoid unnecessary casts, optionality, and loosely shaped data.
- Keep logic in its canonical layer and reuse existing helpers.
- Flag avoidable sequential orchestration and non-atomic updates when a clearer structure exists.

## Primary Review Questions

For every meaningful change, ask:

- Is there a code-judo move that makes it dramatically simpler?
- Does the change improve or worsen local architecture?
- Did it add branching complexity where a better abstraction should exist?
- Is the logic in the right file and layer?
- Did it enlarge a file past a healthy size boundary?
- Are repeated conditionals signaling a missing model or helper?
- Is the implementation direct and legible, or magical and incidental?
- Did it introduce unnecessary casts, optionality, or ad-hoc shapes?
- Is orchestration needlessly sequential or partially applied?

## Escalate Aggressively

Escalate complicated implementations where a cleaner reframing could delete whole categories of complexity, special-case branches in busy flows, copy-pasted logic, feature logic leaking into shared paths, unnecessary wrappers, and logic placed in the wrong layer. Prefer deletion, extraction, typed models, canonical helpers, and explicit ownership boundaries.

## Output

Prioritize findings in this order:

1. Structural regressions
2. Missed simplification opportunities
3. Spaghetti and branching growth
4. Boundary and type-contract problems
5. File-size and decomposition concerns
6. Modularity and abstraction issues
7. Legibility and maintainability

Do not approve merely because behavior works. Approval requires no clear structural regression, no obvious missed simplification, no unjustified file-size explosion, no hacky abstraction, no boundary leak, and no avoidable duplication. Findings must be direct and actionable.
