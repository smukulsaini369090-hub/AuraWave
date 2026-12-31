/* Minimal stub for self-test entrypoints referenced by pffft_common.c. */
int FUNC_VALIDATE_SIMD_A(void) { return 1; }
int FUNC_VALIDATE_SIMD_EX(FILE *DbgOut) { (void)DbgOut; return 1; }
