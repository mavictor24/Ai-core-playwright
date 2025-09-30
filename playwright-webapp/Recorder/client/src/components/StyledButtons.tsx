import { styled } from "@mui/material";
import { Button } from "@mui/material";

const StyledButton = styled(Button)(({ theme }) => ({
  color: theme.palette.text.primary,
  border: `0px solid ${theme.palette.divider}`,
}));

const StyledPrimaryButton = styled(Button)(({ theme }) => ({
  color: theme.palette.common.white,
  backgroundColor: theme.palette.primary.main,
  '&:hover': {
    backgroundColor: theme.palette.primary.dark,
  },
  borderRadius: "8px"
}));

const StyledDangerButton = styled(Button)(({ theme }) => ({
  color: theme.palette.common.white,
  backgroundColor: theme.palette.error.main,
  '&:hover': {
    backgroundColor: theme.palette.error.dark,
  },
  borderRadius: "8px"
}));

export { StyledButton, StyledPrimaryButton, StyledDangerButton };