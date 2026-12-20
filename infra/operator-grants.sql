-- Run after V18 as database admin only. Create login with a unique password
-- first; never grant BYPASSRLS or membership of the API or migration roles.
GRANT USAGE ON SCHEMA public TO businessos_operator;
GRANT SELECT ON public.operator_companies TO businessos_operator;
GRANT SELECT, INSERT, UPDATE ON public.operator_company_access TO businessos_operator;
GRANT SELECT, INSERT ON public.operator_audit TO businessos_operator;
GRANT USAGE ON SEQUENCE public.operator_audit_id_seq TO businessos_operator;
GRANT SELECT, INSERT, UPDATE ON public.operator_auth_state TO businessos_operator;
GRANT INSERT ON public.operator_used_recovery TO businessos_operator;
GRANT SELECT, INSERT, DELETE ON public.operator_sessions TO businessos_operator;
