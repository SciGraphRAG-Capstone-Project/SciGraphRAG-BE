CREATE OR REPLACE FUNCTION enforce_customizable_permission_override()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM permissions permission
        WHERE permission.id = NEW.permission_id
          AND permission.active = TRUE
          AND permission.customizable = TRUE
          AND permission.protected_permission = FALSE
    ) THEN
        RAISE EXCEPTION 'permission override requires an active customizable permission'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;
