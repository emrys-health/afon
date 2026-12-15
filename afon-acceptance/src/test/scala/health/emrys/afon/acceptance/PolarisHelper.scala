package health.emrys.afon.acceptance

import health.emrys.afon.acceptance.AcceptanceTestConfig.instance
import health.emrys.afon.acceptance.PolarisHelper.{principalName, principalRoleName}
import health.emrys.afon.config.AfonProperty
import health.emrys.afon.polaris.config.PolarisUserManager
import org.apache.polaris.core.admin.model.PrincipalWithCredentials

object PolarisHelper {
  val principalName     = instance.getProperties().getValue(AfonProperty.USER_ID)
  // the role that the user's tokens name: Polaris activates no other, and refuses the token if the principal does not have it
  val principalRoleName = PolarisUserManager.userPrincipalRoleName(principalName)
  val principal         = (new PolarisHelper).createPrincipal()
}

class PolarisHelper {
  def createPrincipal(): PrincipalWithCredentials = {
    val userManager = new PolarisUserManager(instance.getProperties)
    val principal   = userManager.recreatePrincipal(principalName)
    userManager.createPrincipalRole(principalRoleName)
    userManager.associatePrincipalRole(principalName, principalRoleName)
    principal
  }
}